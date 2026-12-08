//! Renders a meal (JSON as returned by `GET /meals/{id}`) to PDF, for working on the layout:
//! `cargo run --example recipe_pdf -- meal.json out.pdf [photo.jpg]`

fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [meal, out, rest @ ..] = args.as_slice() else {
        anyhow::bail!("usage: recipe_pdf <meal.json> <out.pdf> [photo]");
    };
    let meal = serde_json::from_slice(&std::fs::read(meal)?)?;
    let photo = rest.first().map(std::fs::read).transpose()?;
    std::fs::write(out, tasky_server::recipe_pdf::render(&meal, photo)?)?;
    Ok(())
}
