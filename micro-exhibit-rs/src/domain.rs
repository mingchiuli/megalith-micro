use anyhow::{Context, Result};
use megalith_api::blog::BlogSensitiveSpan;

pub fn mask(text: &mut String, spans: &[BlogSensitiveSpan], field: i32) -> Result<()> {
    let mut matching = spans.iter().filter(|s| s.r#type == Some(field)).peekable();
    if matching.peek().is_none() {
        return Ok(());
    }
    let mut units: Vec<u16> = text.encode_utf16().collect();
    for span in matching {
        let start = usize::try_from(span.start_index.context("missing span start")?)?;
        let end = usize::try_from(span.end_index.context("missing span end")?)?;
        units
            .get_mut(start..end)
            .context("sensitive span outside text")?
            .fill(b'+' as u16);
    }
    *text = String::from_utf16(&units)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn masks_java_utf16_offsets() {
        let span = BlogSensitiveSpan {
            start_index: Some(1),
            end_index: Some(4),
            r#type: Some(3),
        };
        let mut text = String::from("甲😀乙z");
        mask(&mut text, &[span], 3).unwrap();
        assert_eq!(text, "甲+++z");
    }

    #[test]
    fn rejects_a_split_surrogate_only_in_the_target_field() {
        let spans = [BlogSensitiveSpan {
            start_index: Some(0),
            end_index: Some(1),
            r#type: Some(1),
        }];
        let mut text = String::from("😀");
        mask(&mut text, &spans, 2).unwrap();
        assert_eq!(text, "😀");
        assert!(mask(&mut text, &spans, 1).is_err());
    }
}
