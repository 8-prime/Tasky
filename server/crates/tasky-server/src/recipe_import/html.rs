//! Just enough HTML reading for recipe import: JSON-LD script blocks, a few `<meta>`/`<link>`
//! tags and the title, plus turning HTML snippets into plain text. No DOM is built.

/// A page with a lowercase copy for case-insensitive searching (same byte offsets, since only
/// ASCII letters change).
pub struct Html<'a> {
    src: &'a str,
    lower: String,
}

/// Attributes of a start tag, names lowercased, values with entities decoded.
pub type Attrs = Vec<(String, String)>;

impl<'a> Html<'a> {
    pub fn new(src: &'a str) -> Self {
        Html {
            src,
            lower: src.to_ascii_lowercase(),
        }
    }

    /// Start tags `<name …>`: their attributes and the offset just after the `>`.
    pub fn tags(&self, name: &str) -> Vec<(Attrs, usize)> {
        let needle = format!("<{name}");
        let mut out = Vec::new();
        let mut pos = 0;
        while let Some(i) = self.lower[pos..].find(&needle) {
            let start = pos + i + needle.len();
            pos = start;
            let next = self.lower[start..].chars().next();
            if !next.is_some_and(|c| c.is_ascii_whitespace() || c == '>' || c == '/') {
                continue;
            }
            let (attrs, len) = parse_attrs(&self.src[start..]);
            pos = start + len;
            out.push((attrs, pos));
        }
        out
    }

    /// Raw content from `start` up to the closing `</name`, or to the end.
    fn content_until(&self, start: usize, name: &str) -> &'a str {
        let close = format!("</{name}");
        let end = self.lower[start..]
            .find(&close)
            .map_or(self.src.len(), |i| start + i);
        &self.src[start..end]
    }

    /// Contents of every `<script type="application/ld+json">`.
    pub fn json_ld_blocks(&self) -> Vec<&'a str> {
        let mut blocks = Vec::new();
        // Skips "<script" written inside another script's code.
        let mut inside_until = 0;
        for (attrs, end) in self.tags("script") {
            if end <= inside_until {
                continue;
            }
            let content = self.content_until(end, "script");
            inside_until = end + content.len();
            let is_json_ld = attr(&attrs, "type").is_some_and(|t| {
                let t = t.split(';').next().unwrap_or("").trim();
                t.eq_ignore_ascii_case("application/ld+json")
            });
            if is_json_ld {
                blocks.push(content);
            }
        }
        blocks
    }

    /// `content` of the first `<meta property|name="key">`, trying keys in order.
    pub fn meta(&self, keys: &[&str]) -> Option<String> {
        let metas = self.tags("meta");
        keys.iter().find_map(|key| {
            metas.iter().find_map(|(attrs, _)| {
                let matches = ["property", "name", "itemprop"]
                    .iter()
                    .any(|a| attr(attrs, a).is_some_and(|v| v.trim().eq_ignore_ascii_case(key)));
                matches
                    .then(|| attr(attrs, "content").map(clean_text))
                    .flatten()
                    .filter(|c| !c.is_empty())
            })
        })
    }

    pub fn title(&self) -> Option<String> {
        let (_, end) = self.tags("title").into_iter().next()?;
        Some(clean_text(self.content_until(end, "title"))).filter(|t| !t.is_empty())
    }

    /// `href` of `<link rel="canonical">`.
    pub fn canonical(&self) -> Option<String> {
        self.tags("link").into_iter().find_map(|(attrs, _)| {
            let canonical = attr(&attrs, "rel").is_some_and(|rel| {
                rel.split_ascii_whitespace()
                    .any(|r| r.eq_ignore_ascii_case("canonical"))
            });
            canonical
                .then(|| attr(&attrs, "href").map(|h| h.trim().to_owned()))
                .flatten()
        })
    }
}

fn attr<'b>(attrs: &'b Attrs, name: &str) -> Option<&'b str> {
    attrs
        .iter()
        .find(|(n, _)| n == name)
        .map(|(_, v)| v.as_str())
}

/// Parses attributes up to and including the closing `>`. Returns them and the bytes read.
fn parse_attrs(s: &str) -> (Attrs, usize) {
    let bytes = s.as_bytes();
    let mut attrs = Vec::new();
    let mut i = 0;
    let is_space = |b: u8| b.is_ascii_whitespace();
    loop {
        while i < bytes.len() && (is_space(bytes[i]) || bytes[i] == b'/') {
            i += 1;
        }
        if i >= bytes.len() {
            return (attrs, i);
        }
        if bytes[i] == b'>' {
            return (attrs, i + 1);
        }
        let name_start = i;
        while i < bytes.len() && !is_space(bytes[i]) && !matches!(bytes[i], b'=' | b'>' | b'/') {
            i += 1;
        }
        let name = s[name_start..i].to_ascii_lowercase();
        while i < bytes.len() && is_space(bytes[i]) {
            i += 1;
        }
        let mut value = String::new();
        if i < bytes.len() && bytes[i] == b'=' {
            i += 1;
            while i < bytes.len() && is_space(bytes[i]) {
                i += 1;
            }
            if i < bytes.len() && (bytes[i] == b'"' || bytes[i] == b'\'') {
                let quote = bytes[i];
                let start = i + 1;
                let end = bytes[start..]
                    .iter()
                    .position(|&b| b == quote)
                    .map_or(bytes.len(), |p| start + p);
                value = s[start..end].to_owned();
                i = (end + 1).min(bytes.len());
            } else {
                let start = i;
                while i < bytes.len() && !is_space(bytes[i]) && bytes[i] != b'>' {
                    i += 1;
                }
                value = s[start..i].to_owned();
            }
        }
        if !name.is_empty() {
            attrs.push((name, decode_entities(&value)));
        }
    }
}

pub fn decode_entities(s: &str) -> String {
    if s.contains('&') {
        html_escape::decode_html_entities(s).into_owned()
    } else {
        s.to_owned()
    }
}

/// Removes tags (keeping a `<` that doesn't start one), so entities are decoded afterwards.
fn strip_tags(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find('<') {
        out.push_str(&rest[..i]);
        let after = &rest[i + 1..];
        let starts_tag = after
            .chars()
            .next()
            .is_some_and(|c| c.is_ascii_alphabetic() || c == '/' || c == '!');
        match after.find('>') {
            Some(end) if starts_tag => {
                out.push(' ');
                rest = &after[end + 1..];
            }
            _ => {
                out.push('<');
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

fn collapse_whitespace(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// HTML snippet → one line of plain text: tags removed, entities decoded, whitespace collapsed.
pub fn clean_text(s: &str) -> String {
    // Twice, so double-encoded text (`&amp;amp;`, `&lt;b&gt;`) found on real pages comes out
    // clean too.
    let once = decode_entities(&strip_tags(s));
    collapse_whitespace(&decode_entities(&strip_tags(&once)))
}

/// HTML snippet → non-empty lines: line breaks, paragraphs and list items start a new line.
pub fn text_lines(s: &str) -> Vec<String> {
    let mut marked = String::with_capacity(s.len());
    let lower = s.to_ascii_lowercase();
    let mut last = 0;
    for (i, _) in lower.match_indices('<') {
        let tag = &lower[i + 1..];
        let breaks = ["br", "p", "/p", "li", "/li", "div", "/div", "ol", "ul"]
            .iter()
            .any(|t| {
                tag.starts_with(t)
                    && tag[t.len()..]
                        .chars()
                        .next()
                        .is_some_and(|c| c == '>' || c == '/' || c.is_ascii_whitespace())
            });
        if breaks {
            marked.push_str(&s[last..i]);
            marked.push('\n');
            last = i;
        }
    }
    marked.push_str(&s[last..]);
    marked
        .split(['\n', '\r'])
        .map(clean_text)
        .filter(|l| !l.is_empty())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleans_text() {
        assert_eq!(
            clean_text("  <b>Mac &amp; cheese</b>&nbsp;&#8211; quick\n\t"),
            "Mac & cheese – quick"
        );
        assert_eq!(clean_text("a < b and 3<4"), "a < b and 3<4");
        assert_eq!(clean_text("Fish &amp;amp; chips"), "Fish & chips");
        assert_eq!(clean_text("&lt;p&gt;Stir&lt;/p&gt;"), "Stir");
    }

    #[test]
    fn splits_lines() {
        assert_eq!(
            text_lines("<p>Boil water.</p><p>Add pasta.<br/>Stir.</p>\n\nServe."),
            ["Boil water.", "Add pasta.", "Stir.", "Serve."]
        );
    }

    #[test]
    fn reads_tags() {
        let page = r#"<HTML><head><Title>My &amp; title</title>
            <meta property='og:title' content="OG &quot;title&quot;">
            <meta name=description content=plain>
            <link rel="alternate canonical" href="https://x.test/a">
            <script>var a = "<script type=application/ld+json>";</script>
            <script type="application/ld+json; charset=utf-8">{"a":1}</SCRIPT>
            <scripts></scripts></head>"#;
        let html = Html::new(page);
        assert_eq!(html.title().as_deref(), Some("My & title"));
        assert_eq!(html.meta(&["og:title"]).as_deref(), Some("OG \"title\""));
        assert_eq!(
            html.meta(&["og:image", "description"]).as_deref(),
            Some("plain")
        );
        assert_eq!(html.canonical().as_deref(), Some("https://x.test/a"));
        assert_eq!(html.json_ld_blocks(), [r#"{"a":1}"#]);
    }
}
