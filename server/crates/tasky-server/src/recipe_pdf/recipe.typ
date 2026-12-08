// A recipe page in the style of a traditional cookbook. The data comes from `/recipe.json`
// (built by `recipe_pdf::View`); the photo, if any, from `/photo`.

#let r = json("/recipe.json")
#let ink = rgb("#2b2420")
#let accent = rgb("#8a3324")
#let muted = rgb("#6f6259")
#let hairline = rgb("#c9b9a6")

#set document(title: r.name, author: "Tasky")
#set page(
  paper: "a4",
  margin: (top: 2.2cm, bottom: 2.4cm, x: 2.1cm),
  footer: context {
    set text(size: 8.5pt, fill: muted)
    set align(center)
    line(length: 100%, stroke: 0.4pt + hairline)
    v(-4pt)
    grid(
      columns: (1fr, auto, 1fr),
      align: (left, center, right),
      if r.source != none { text(style: "italic")[From #r.source] },
      text(fill: accent, font: "Libertinus Serif")[❧],
      smallcaps(lower(r.name)) + [ · ] + counter(page).display(),
    )
  },
)
#set text(font: ("New Computer Modern", "Libertinus Serif"), size: 10.5pt, fill: ink, lang: r.lang, number-type: "old-style")
#set par(justify: true, leading: 0.62em, spacing: 0.9em)

#let caps(body) = text(tracking: 0.12em, smallcaps(lower(body)))
#let ornament = {
  set align(center)
  box(width: 34%, line(length: 100%, stroke: 0.5pt + hairline))
  h(0.6em)
  box(baseline: 15%, text(size: 13pt, fill: accent, font: "Libertinus Serif")[❧])
  h(0.6em)
  box(width: 34%, line(length: 100%, stroke: 0.5pt + hairline))
}
#let heading-label(body) = block(above: 0pt, below: 0.9em, {
  text(size: 12.5pt, fill: accent, caps(body))
  v(-0.55em)
  line(length: 100%, stroke: 0.5pt + hairline)
})

// Title block.
#align(center, {
  set par(justify: false)
  if r.kicker != none {
    text(size: 9.5pt, fill: accent, caps(r.kicker))
    v(0.4em)
  }
  text(size: 30pt, weight: "regular", hyphenate: false, number-type: "lining", r.name)
  v(0.3em)
  ornament
  if r.facts.len() > 0 {
    v(0.2em)
    text(size: 9.5pt, fill: muted, r.facts.map(caps).join(text(fill: accent)[#h(0.6em)·#h(0.6em)]))
  }
})

#if r.headnote != none {
  v(0.6em)
  pad(x: 1.2cm, {
    set par(justify: true, leading: 0.6em)
    set text(style: "italic", size: 10.5pt, fill: muted)
    for (i, p) in r.headnote.enumerate() {
      if i > 0 { parbreak() }
      p
    }
  })
}

#if r.photo {
  v(0.8em)
  block(
    width: 100%,
    height: 7.6cm,
    clip: true,
    radius: 1pt,
    stroke: 0.5pt + hairline,
    image("/photo", width: 100%, height: 100%, fit: "cover"),
  )
}

#v(1.1em)

#let ingredients = {
  heading-label[Ingredients]
  set par(justify: false, leading: 0.5em)
  for (i, group) in r.ingredients.enumerate() {
    if group.title != none {
      block(above: if i == 0 { 0.2em } else { 1.1em }, below: 0.55em,
        text(style: "italic", fill: accent, group.title))
    }
    for item in group.items {
      block(above: 0pt, below: 0.48em, breakable: false, {
        set text(size: 10pt)
        grid(
          columns: (1.7cm, 1fr),
          column-gutter: 0.5em,
          align(right, text(number-type: "lining", item.qty)),
          {
            item.name
            if item.note != none { text(fill: muted, style: "italic")[, #item.note] }
          },
        )
      })
    }
  }
}

#let method = {
  heading-label[Method]
  for (i, group) in r.method.enumerate() {
    if group.title != none {
      block(above: if i == 0 { 0.2em } else { 1.2em }, below: 0.6em,
        text(style: "italic", fill: accent, group.title))
    }
    for step in group.steps {
      block(above: 0pt, below: 0.75em, grid(
        columns: (1.6em, 1fr),
        column-gutter: 0.4em,
        text(size: 13pt, fill: accent, weight: "bold", number-type: "old-style", str(step.number)),
        par(step.text),
      ))
    }
  }
}

#if r.ingredients.len() > 0 and r.method.len() > 0 {
  grid(
    columns: (35%, 1fr),
    column-gutter: 1.4em,
    ingredients,
    grid.cell(stroke: (left: 0.5pt + hairline), inset: (left: 1.4em), method),
  )
} else if r.ingredients.len() > 0 {
  pad(x: 18%, ingredients)
} else if r.method.len() > 0 {
  method
}

#if r.tags.len() > 0 {
  v(1fr)
  align(center, text(size: 8.5pt, fill: muted, r.tags.map(caps).join(h(0.5em) + text(fill: accent)[·] + h(0.5em))))
}
