//! Hybrid logical clock timestamps used for last-writer-wins.
//!
//! Format: `<12 lowercase hex: unix ms>-<4 lowercase hex: counter>-<node id>`,
//! e.g. `0193a4f1c2d0-0000-7f3a9c01e5b24d88`. The ms and counter parts are fixed width,
//! so plain string comparison orders timestamps by (ms, counter, node).

use std::sync::Mutex;

use tasky_api::RejectCode;

use crate::util::now_ms;

/// Ops stamped further than this into the future (by server time) are rejected, so a phone with
/// a wrong clock can't make its edits win forever.
pub const MAX_SKEW_MS: i64 = 5 * 60 * 1000;

pub fn validate(hlc: &str, now_ms: i64) -> Result<(), (RejectCode, String)> {
    let invalid = || (RejectCode::InvalidHlc, format!("malformed hlc {hlc:?}"));
    let mut parts = hlc.splitn(3, '-');
    let (ms, counter, node) = match (parts.next(), parts.next(), parts.next()) {
        (Some(ms), Some(c), Some(n)) => (ms, c, n),
        _ => return Err(invalid()),
    };
    let is_hex = |s: &str| {
        s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    };
    if ms.len() != 12 || !is_hex(ms) || counter.len() != 4 || !is_hex(counter) {
        return Err(invalid());
    }
    if node.is_empty()
        || node.len() > 32
        || !node
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit())
    {
        return Err(invalid());
    }
    let ms = i64::from_str_radix(ms, 16).map_err(|_| invalid())?;
    if ms > now_ms + MAX_SKEW_MS {
        return Err((
            RejectCode::ClockSkew,
            format!("hlc is {}s ahead of server time", (ms - now_ms) / 1000),
        ));
    }
    Ok(())
}

/// Parses the `(ms, counter)` part of a valid HLC.
fn parse(hlc: &str) -> Option<(i64, u32)> {
    let mut parts = hlc.splitn(3, '-');
    let ms = i64::from_str_radix(parts.next()?, 16).ok()?;
    let counter = u32::from_str_radix(parts.next()?, 16).ok()?;
    Some((ms, counter))
}

/// Mints HLCs for changes the server makes on a user's behalf (the REST API). They increase
/// strictly within the process, and [`Clock::after`] makes one newer than an entity's existing
/// clocks, so a REST edit wins over earlier edits even if a phone's clock ran a little ahead.
pub struct Clock {
    node: &'static str,
    last: Mutex<(i64, u32)>,
}

impl Clock {
    pub fn new(node: &'static str) -> Self {
        Clock {
            node,
            last: Mutex::new((0, 0)),
        }
    }

    /// A fresh HLC, newer than every one this clock made before.
    pub fn now(&self) -> String {
        self.after(None)
    }

    /// A fresh HLC that is also newer than `floor` (e.g. the newest clock of an entity).
    pub fn after(&self, floor: Option<&str>) -> String {
        let mut last = self.last.lock().unwrap();
        let mut next = (now_ms(), 0);
        for bound in [Some(*last), floor.and_then(parse)].into_iter().flatten() {
            if next <= bound {
                next = if bound.1 >= 0xffff {
                    (bound.0 + 1, 0)
                } else {
                    (bound.0, bound.1 + 1)
                };
            }
        }
        *last = next;
        format!("{:012x}-{:04x}-{}", next.0, next.1, self.node)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clock_is_monotonic_and_beats_a_floor() {
        let clock = Clock::new("api");
        let a = clock.now();
        let b = clock.now();
        assert!(a < b, "{a} {b}");
        assert!(validate(&b, now_ms()).is_ok());
        let ahead = format!("{:012x}-0007-zzzz", now_ms() + 60_000);
        let c = clock.after(Some(&ahead));
        assert!(c > ahead, "{c} {ahead}");
        assert!(clock.now() > c);
        let full = format!("{:012x}-ffff-zzzz", now_ms() + 60_000);
        let d = clock.after(Some(&full));
        assert!(d > full && validate(&d, now_ms()).is_ok(), "{d}");
    }

    const NOW: i64 = 0x0193a4f1c2d0;

    #[test]
    fn accepts_valid() {
        assert!(validate("0193a4f1c2d0-0000-7f3a9c01e5b24d88", NOW).is_ok());
        assert!(validate("000000000000-ffff-a", NOW).is_ok());
    }

    #[test]
    fn rejects_malformed() {
        for bad in [
            "",
            "0193a4f1c2d0-0000",
            "0193A4F1C2D0-0000-node",
            "193a4f1c2d0-0000-node",
            "0193a4f1c2d0-000-node",
            "0193a4f1c2d0-0000-",
            "0193a4f1c2d0-0000-No-de",
        ] {
            assert_eq!(
                validate(bad, NOW).unwrap_err().0,
                RejectCode::InvalidHlc,
                "{bad}"
            );
        }
    }

    #[test]
    fn rejects_future() {
        let future = format!("{:012x}-0000-n", NOW + MAX_SKEW_MS + 1);
        assert_eq!(validate(&future, NOW).unwrap_err().0, RejectCode::ClockSkew);
    }

    #[test]
    fn string_order_matches_time_order() {
        let a = format!("{:012x}-{:04x}-n", 255, 3);
        let b = format!("{:012x}-{:04x}-n", 256, 0);
        let c = format!("{:012x}-{:04x}-n", 256, 1);
        assert!(a < b && b < c);
    }
}
