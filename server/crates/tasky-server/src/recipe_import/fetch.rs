//! Fetching a page a member asked for, without letting them reach into the server's network.
//!
//! - Only `http`/`https` URLs without credentials.
//! - Every hop (the URL and each redirect, at most [`MAX_REDIRECTS`]) is resolved here and
//!   refused if any address isn't public ([`is_public`]). The request then connects to exactly
//!   the vetted addresses (`resolve_to_addrs`), so a second DNS answer can't swap in another
//!   one (DNS rebinding). Proxies from the environment are ignored for the same reason.
//! - [`TIMEOUT`] for everything, at most [`MAX_BYTES`] read, HTML only ([`fetch_image`]:
//!   images only, at most [`MAX_IMAGE_BYTES`]).

use std::{
    net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr},
    time::Duration,
};

use reqwest::{
    Url,
    header::{ACCEPT, ACCEPT_LANGUAGE, CONTENT_LENGTH, CONTENT_TYPE, LOCATION},
    redirect,
};
use url::Host;

/// Most bytes read from a page. Recipe pages are rarely above 1 MB.
pub const MAX_BYTES: usize = 3 * 1024 * 1024;
/// Most bytes read from a recipe photo.
pub const MAX_IMAGE_BYTES: usize = 8 * 1024 * 1024;
/// Time for the whole fetch, redirects included.
pub const TIMEOUT: Duration = Duration::from_secs(10);
pub const MAX_REDIRECTS: usize = 5;
/// Browser-like, so sites serve their normal page, and naming Tasky so they know who's asking.
pub const USER_AGENT: &str = concat!(
    "Mozilla/5.0 (compatible; Tasky/",
    env!("CARGO_PKG_VERSION"),
    "; recipe import; +https://github.com/8-prime/Tasky)"
);

#[derive(Debug, thiserror::Error, PartialEq)]
pub enum FetchError {
    #[error("{0}")]
    InvalidUrl(String),
    #[error("{0}")]
    Blocked(String),
    #[error("{0}")]
    Failed(String),
    #[error("the page is larger than {} MB", MAX_BYTES / 1024 / 1024)]
    TooLarge,
    #[error("{0}")]
    NotHtml(String),
}

use FetchError::*;

/// A fetched page: its HTML and the URL it was finally served from.
#[derive(Debug)]
pub struct Page {
    pub url: Url,
    pub html: String,
}

/// Parses and checks a URL given by a member.
pub fn parse_url(input: &str) -> Result<Url, FetchError> {
    let url = Url::parse(input.trim()).map_err(|_| InvalidUrl("not a valid URL".into()))?;
    check_url(&url)?;
    Ok(url)
}

fn check_url(url: &Url) -> Result<(), FetchError> {
    if !matches!(url.scheme(), "http" | "https") {
        return Err(InvalidUrl(format!(
            "only http and https URLs can be imported, not {}:",
            url.scheme()
        )));
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err(InvalidUrl(
            "URLs with a user name or password aren't allowed".into(),
        ));
    }
    if url.host().is_none() {
        return Err(InvalidUrl("the URL has no host".into()));
    }
    Ok(())
}

/// Fetches an HTML page. With `allow_private`, non-public addresses are allowed (tests and
/// self-hosters who opt in; see `Config::recipe_import_allow_private`).
pub async fn fetch(url: Url, allow_private: bool) -> Result<Page, FetchError> {
    let (url, body, content_type) = fetch_within_timeout(url, allow_private, Want::Html).await?;
    let html = decode(&body, content_type.as_deref());
    Ok(Page { url, html })
}

/// Fetches an image (e.g. a recipe photo), with the same checks as [`fetch`].
pub async fn fetch_image(url: Url, allow_private: bool) -> Result<Vec<u8>, FetchError> {
    Ok(fetch_within_timeout(url, allow_private, Want::Image)
        .await?
        .1)
}

#[derive(Clone, Copy, PartialEq)]
enum Want {
    Html,
    Image,
}

impl Want {
    fn max_bytes(self) -> usize {
        match self {
            Want::Html => MAX_BYTES,
            Want::Image => MAX_IMAGE_BYTES,
        }
    }
}

/// The final URL, the body and its content type.
type Fetched = (Url, Vec<u8>, Option<String>);

async fn fetch_within_timeout(
    url: Url,
    allow_private: bool,
    want: Want,
) -> Result<Fetched, FetchError> {
    tokio::time::timeout(TIMEOUT, fetch_hops(url, allow_private, want))
        .await
        .unwrap_or_else(|_| {
            Err(Failed(format!(
                "the page didn't load within {} seconds",
                TIMEOUT.as_secs()
            )))
        })
}

async fn fetch_hops(mut url: Url, allow_private: bool, want: Want) -> Result<Fetched, FetchError> {
    for _ in 0..=MAX_REDIRECTS {
        check_url(&url)?;
        let addrs = resolve(&url, allow_private).await?;
        let mut builder = reqwest::Client::builder()
            .redirect(redirect::Policy::none())
            .no_proxy()
            .user_agent(USER_AGENT)
            .connect_timeout(TIMEOUT);
        if let Some(Host::Domain(domain)) = url.host() {
            builder = builder.resolve_to_addrs(domain, &addrs);
        }
        let client = builder
            .build()
            .map_err(|e| Failed(format!("couldn't set up the request: {e}")))?;
        let mut res = client
            .get(url.clone())
            .header(
                ACCEPT,
                match want {
                    Want::Html => "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5",
                    Want::Image => "image/jpeg,image/png,image/webp,image/gif;q=0.9,*/*;q=0.5",
                },
            )
            .header(ACCEPT_LANGUAGE, "en,de;q=0.9,*;q=0.5")
            .send()
            .await
            .map_err(|e| Failed(format!("couldn't load the page: {}", root_cause(&e))))?;

        let status = res.status();
        if status.is_redirection() {
            let location = res
                .headers()
                .get(LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| Failed(format!("HTTP {} without a location", status.as_u16())))?;
            url = url
                .join(location.trim())
                .map_err(|_| Failed("the page redirected to an invalid URL".into()))?;
            continue;
        }
        if !status.is_success() {
            return Err(Failed(format!(
                "the page answered with HTTP {}",
                status.as_u16()
            )));
        }

        let content_type = res
            .headers()
            .get(CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(str::to_ascii_lowercase);
        if let Some(ct) = &content_type {
            let mime = ct.split(';').next().unwrap_or("").trim();
            match want {
                Want::Html => {
                    if !(mime == "text/html" || mime == "application/xhtml+xml" || mime.is_empty())
                    {
                        return Err(NotHtml(format!("the URL points to {mime}, not a web page")));
                    }
                }
                Want::Image => {
                    if !(mime.starts_with("image/")
                        || mime == "application/octet-stream"
                        || mime.is_empty())
                    {
                        return Err(Failed(format!("the URL points to {mime}, not an image")));
                    }
                }
            }
        }
        let declared = res
            .headers()
            .get(CONTENT_LENGTH)
            .and_then(|v| v.to_str().ok()?.parse::<usize>().ok());
        if declared.is_some_and(|n| n > want.max_bytes()) {
            return Err(TooLarge);
        }
        let mut body = Vec::new();
        while let Some(chunk) = res
            .chunk()
            .await
            .map_err(|e| Failed(format!("couldn't read the page: {}", root_cause(&e))))?
        {
            if body.len() + chunk.len() > want.max_bytes() {
                return Err(TooLarge);
            }
            body.extend_from_slice(&chunk);
        }
        return Ok((url, body, content_type));
    }
    Err(Failed(format!("more than {MAX_REDIRECTS} redirects")))
}

/// Addresses to connect to for the URL's host, all checked.
async fn resolve(url: &Url, allow_private: bool) -> Result<Vec<SocketAddr>, FetchError> {
    let port = url.port_or_known_default().unwrap_or(80);
    let addrs: Vec<SocketAddr> = match url.host() {
        Some(Host::Ipv4(ip)) => vec![SocketAddr::new(ip.into(), port)],
        Some(Host::Ipv6(ip)) => vec![SocketAddr::new(ip.into(), port)],
        Some(Host::Domain(domain)) => tokio::net::lookup_host((domain, port))
            .await
            .map_err(|_| Failed(format!("couldn't find the server {domain}")))?
            .collect(),
        None => return Err(InvalidUrl("the URL has no host".into())),
    };
    if addrs.is_empty() {
        return Err(Failed("the server's name has no addresses".into()));
    }
    if !allow_private && addrs.iter().any(|a| !is_public(a.ip())) {
        return Err(Blocked(format!(
            "{} is a local or private address; only public web pages can be imported",
            url.host_str().unwrap_or_default()
        )));
    }
    Ok(addrs)
}

fn root_cause(e: &dyn std::error::Error) -> String {
    let mut cause = e;
    while let Some(next) = cause.source() {
        cause = next;
    }
    cause.to_string()
}

/// Page bytes as text: UTF-8, or Latin-1 when the page says so.
fn decode(body: &[u8], content_type: Option<&str>) -> String {
    let head = String::from_utf8_lossy(&body[..body.len().min(2048)]).to_ascii_lowercase();
    let charset_of = |s: &str| {
        s.find("charset=").map(|i| {
            s[i + 8..]
                .trim_start_matches(['"', '\''])
                .chars()
                .take_while(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
                .collect::<String>()
        })
    };
    let charset = content_type
        .and_then(charset_of)
        .or_else(|| charset_of(&head))
        .unwrap_or_default();
    if matches!(
        charset.as_str(),
        "iso-8859-1" | "iso-8859-15" | "latin1" | "latin-1" | "windows-1252" | "cp1252"
    ) && std::str::from_utf8(body).is_err()
    {
        body.iter().map(|&b| b as char).collect()
    } else {
        String::from_utf8_lossy(body).into_owned()
    }
}

/// Whether an address is on the public internet. Refuses loopback, private (RFC 1918),
/// shared/CGNAT, link-local (incl. cloud metadata at 169.254.169.254), documentation,
/// benchmarking, multicast, reserved and unspecified addresses, IPv6 unique-local and
/// link-local, and IPv4 embedded in IPv6 (mapped, compatible, NAT64, 6to4) by its IPv4 part.
pub fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => is_public_v4(ip),
        IpAddr::V6(ip) => is_public_v6(ip),
    }
}

fn is_public_v4(ip: Ipv4Addr) -> bool {
    let [a, b, c, _] = ip.octets();
    let blocked = a == 0 // "this network", unspecified
        || a == 10 // private
        || a == 127 // loopback
        || (a == 100 && (64..128).contains(&b)) // shared address space (CGNAT)
        || (a == 169 && b == 254) // link-local, cloud metadata
        || (a == 172 && (16..32).contains(&b)) // private
        || (a == 192 && b == 0 && c == 0) // IETF protocol assignments
        || (a == 192 && b == 0 && c == 2) // documentation
        || (a == 192 && b == 88 && c == 99) // 6to4 relay anycast
        || (a == 192 && b == 168) // private
        || (a == 198 && (b == 18 || b == 19)) // benchmarking
        || (a == 198 && b == 51 && c == 100) // documentation
        || (a == 203 && b == 0 && c == 113) // documentation
        || a >= 224; // multicast, reserved, broadcast
    !blocked
}

fn is_public_v6(ip: Ipv6Addr) -> bool {
    if let Some(v4) = ip.to_ipv4_mapped() {
        return is_public_v4(v4);
    }
    let s = ip.segments();
    let embedded =
        |hi: u16, lo: u16| Ipv4Addr::new((hi >> 8) as u8, hi as u8, (lo >> 8) as u8, lo as u8);
    // ::, ::1 and the deprecated IPv4-compatible ::a.b.c.d.
    if s[..6] == [0; 6] {
        return false;
    }
    // NAT64 well-known prefix 64:ff9b::/96: judge the IPv4 address it stands for.
    if s[0] == 0x64 && s[1] == 0xff9b && s[2..6] == [0; 4] {
        return is_public_v4(embedded(s[6], s[7]));
    }
    // 6to4 2002::/16 carries an IPv4 address in bits 16–48.
    if s[0] == 0x2002 {
        return is_public_v4(embedded(s[1], s[2]));
    }
    // Only global unicast (2000::/3). This excludes unique-local fc00::/7, link-local
    // fe80::/10, multicast ff00::/8, NAT64 local-use 64:ff9b:1::/48, discard 100::/64…
    if s[0] & 0xe000 != 0x2000 {
        return false;
    }
    // 2001::/23 IETF protocol assignments (Teredo, benchmarking, ORCHID…),
    // documentation 2001:db8::/32 and 3fff::/20.
    let blocked = (s[0] == 0x2001 && s[1] < 0x0200)
        || (s[0] == 0x2001 && s[1] == 0x0db8)
        || (s[0] == 0x3fff && s[1] < 0x1000);
    !blocked
}

#[cfg(test)]
mod tests {
    use super::*;

    fn public(ip: &str) -> bool {
        is_public(ip.parse().unwrap())
    }

    #[test]
    fn blocks_non_public_ipv4() {
        for ip in [
            "0.0.0.0",
            "0.1.2.3",
            "127.0.0.1",
            "127.255.255.254",
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.1.1",
            "169.254.169.254",
            "169.254.0.1",
            "100.64.0.1",
            "100.127.255.255",
            "192.0.0.8",
            "192.0.2.1",
            "198.18.0.1",
            "198.51.100.7",
            "203.0.113.9",
            "224.0.0.1",
            "239.255.255.250",
            "240.0.0.1",
            "255.255.255.255",
        ] {
            assert!(!public(ip), "{ip} should be blocked");
        }
    }

    #[test]
    fn allows_public_ipv4() {
        for ip in [
            "1.1.1.1",
            "8.8.8.8",
            "93.184.215.14",
            "172.15.0.1",
            "172.32.0.1",
            "100.63.255.255",
            "100.128.0.1",
            "192.169.0.1",
            "169.253.0.1",
        ] {
            assert!(public(ip), "{ip} should be allowed");
        }
    }

    #[test]
    fn blocks_non_public_ipv6() {
        for ip in [
            "::",
            "::1",
            "::127.0.0.1",
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.1",
            "::ffff:169.254.169.254",
            "::ffff:192.168.0.1",
            "64:ff9b::7f00:1",
            "64:ff9b:1::1",
            "2002:7f00:1::1",
            "2002:c0a8:101::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "fec0::1",
            "ff02::1",
            "100::1",
            "2001::1",
            "2001:db8::1",
            "3fff::1",
        ] {
            assert!(!public(ip), "{ip} should be blocked");
        }
    }

    #[test]
    fn allows_public_ipv6() {
        for ip in [
            "2606:4700:4700::1111",
            "2a00:1450:4001:830::200e",
            "::ffff:8.8.8.8",
            "64:ff9b::808:808",
            "2002:808:808::1",
        ] {
            assert!(public(ip), "{ip} should be allowed");
        }
    }

    #[test]
    fn checks_urls() {
        assert!(parse_url("https://example.com/recipe").is_ok());
        assert!(parse_url("  http://example.com:8080/x?y=1  ").is_ok());
        for bad in [
            "ftp://example.com/x",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "gopher://example.com",
            "https://user:pass@example.com/",
            "https://user@example.com/",
            "example.com/recipe",
            "",
        ] {
            assert!(
                matches!(parse_url(bad), Err(InvalidUrl(_))),
                "{bad} should be rejected"
            );
        }
    }

    #[tokio::test]
    async fn refuses_private_hosts_before_connecting() {
        for url in [
            "http://127.0.0.1/",
            "http://localhost:8080/",
            "http://[::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.1.2.3/",
            "http://2130706433/",
            "http://0x7f.1/",
        ] {
            let res = fetch(parse_url(url).unwrap(), false).await;
            assert!(matches!(res, Err(Blocked(_))), "{url}: {res:?}");
        }
    }

    #[test]
    fn decodes_latin1_pages() {
        let body = b"<meta charset=\"iso-8859-1\"><title>K\xe4sesp\xe4tzle</title>";
        assert!(decode(body, None).contains("Käsespätzle"));
        assert_eq!(
            decode("Käse".as_bytes(), Some("text/html; charset=utf-8")),
            "Käse"
        );
    }
}
