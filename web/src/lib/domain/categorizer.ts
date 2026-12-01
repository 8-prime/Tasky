/**
 * Guesses the built-in category of an item from its name ("Hafermilch" → `dairy`), in English
 * and German. Only used when nobody picked a category by hand, so a wrong guess costs one click.
 * A port of the Android app's `domain/Categorizer.kt`: keep both in step.
 *
 * Rules, first match wins:
 * 1. A word that changes where the item is kept ("frozen", "TK", "canned") decides.
 * 2. The longest known phrase in the name ("peanut butter", "passierte tomaten").
 * 3. Words from last to first, because the last word usually says what the thing is
 *    ("chocolate milk" is milk, "milk chocolate" is chocolate). A word matches a keyword exactly,
 *    or ends with one, which covers German compounds ("Vollmilch", "Rinderhackfleisch").
 *    Simple plurals are tried too ("tomatoes", "Kartoffeln").
 */

/** Lowercase ASCII words: umlauts spelled out (ä → ae, ß → ss), accents dropped, punctuation as spaces. */
export function normalize(text: string): string {
  const spelled = text
    .toLowerCase()
    .replaceAll('ä', 'ae')
    .replaceAll('ö', 'oe')
    .replaceAll('ü', 'ue')
    .replaceAll('ß', 'ss');
  const plain = spelled.normalize('NFD').replace(/\p{Mn}+/gu, '');
  return plain.replace(/[^a-z]+/g, ' ').trim();
}

const FROZEN_WORDS = new Set(['frozen', 'tk', 'tiefgekuehlt', 'gefroren']);
const CANNED_WORDS = new Set(['canned', 'tinned']);

/** Built-in key → keywords, written naturally; normalized on load. */
export const KEYWORDS: Record<string, string[]> = {
  produce: [
    'fruit', 'vegetables', 'veggies', 'apple', 'banana', 'orange', 'lemon', 'lime', 'pear', 'grape',
    'grapes', 'grapefruit', 'peach', 'nectarine', 'plum', 'apricot', 'cherry', 'strawberry', 'raspberry',
    'blueberry', 'blackberry', 'berry', 'kiwi', 'mango', 'pineapple', 'melon', 'watermelon', 'avocado',
    'pomegranate', 'fig', 'tomato', 'cherry tomatoes', 'potato', 'sweet potato', 'onion', 'red onion',
    'shallot', 'garlic', 'ginger', 'carrot', 'cucumber', 'zucchini', 'courgette', 'eggplant', 'aubergine',
    'peppers', 'bell pepper', 'red pepper', 'green pepper', 'yellow pepper', 'chili', 'chilli', 'lettuce',
    'salad', 'rocket', 'arugula', 'spinach', 'kale', 'cabbage', 'broccoli', 'cauliflower', 'celery', 'leek',
    'asparagus', 'mushroom', 'radish', 'beetroot', 'pumpkin', 'squash', 'fennel', 'herbs', 'parsley',
    'basil', 'coriander', 'cilantro', 'mint', 'dill', 'chives', 'spring onion', 'spring onions', 'scallion',
    'sprouts', 'peas', 'obst', 'gemüse', 'apfel', 'äpfel', 'banane', 'zitrone', 'limette', 'birne', 'traube',
    'weintraube', 'pfirsich', 'nektarine', 'pflaume', 'zwetschge', 'aprikose', 'kirsche', 'erdbeere',
    'himbeere', 'heidelbeere', 'blaubeere', 'brombeere', 'johannisbeere', 'beere', 'ananas', 'melone',
    'wassermelone', 'granatapfel', 'feige', 'tomate', 'kirschtomate', 'kartoffel', 'süßkartoffel', 'zwiebel',
    'schalotte', 'knoblauch', 'ingwer', 'karotte', 'möhre', 'mohrrübe', 'gurke', 'paprika', 'salat',
    'kopfsalat', 'eisbergsalat', 'feldsalat', 'rucola', 'spinat', 'grünkohl', 'kohl', 'weißkohl', 'rotkohl',
    'wirsing', 'brokkoli', 'blumenkohl', 'sellerie', 'lauch', 'porree', 'spargel', 'pilze', 'champignon',
    'champignons', 'radieschen', 'rote bete', 'kürbis', 'fenchel', 'kräuter', 'petersilie', 'basilikum',
    'koriander', 'minze', 'schnittlauch', 'frühlingszwiebel', 'lauchzwiebel', 'kohlrabi', 'rhabarber',
    'erbsen',
  ],
  bakery: [
    'bread', 'loaf', 'baguette', 'roll', 'rolls', 'bun', 'buns', 'bagel', 'croissant', 'toast', 'sourdough',
    'ciabatta', 'pita', 'brioche', 'muffin', 'donut', 'doughnut', 'cake', 'brot', 'brötchen', 'semmel',
    'schrippe', 'weckle', 'toastbrot', 'brezel', 'breze', 'laugenbrezel', 'laugenstange', 'kuchen',
    'vollkornbrot', 'knäckebrot', 'fladenbrot', 'croissants', 'berliner',
  ],
  meat_fish: [
    'meat', 'beef', 'steak', 'pork', 'chicken', 'chicken breast', 'turkey', 'lamb', 'veal', 'mince',
    'minced meat', 'ground beef', 'bacon', 'ham', 'sausage', 'salami', 'prosciutto', 'chorizo', 'schnitzel',
    'fish', 'salmon', 'cod', 'shrimp', 'prawns', 'mussels', 'trout', 'herring', 'burger patties', 'fleisch',
    'hackfleisch', 'hack', 'gehacktes', 'rind', 'rindfleisch', 'schwein', 'schweinefleisch', 'hähnchen',
    'hühnchen', 'hähnchenbrust', 'huhn', 'pute', 'putenbrust', 'lamm', 'kalb', 'speck', 'schinken', 'wurst',
    'würstchen', 'bratwurst', 'aufschnitt', 'leberwurst', 'fisch', 'lachs', 'kabeljau', 'garnelen',
    'forelle', 'gulasch', 'frikadellen', 'hering', 'matjes', 'filet',
  ],
  dairy: [
    'milk', 'butter', 'cheese', 'cream', 'yogurt', 'yoghurt', 'quark', 'eggs', 'egg', 'sour cream',
    'cream cheese', 'mozzarella', 'parmesan', 'cheddar', 'feta', 'gouda', 'brie', 'camembert', 'ricotta',
    'mascarpone', 'cottage cheese', 'kefir', 'buttermilk', 'margarine', 'creme fraiche', 'whipped cream',
    'skyr', 'halloumi', 'milch', 'käse', 'sahne', 'schlagsahne', 'joghurt', 'jogurt', 'eier', 'ei',
    'schmand', 'frischkäse', 'emmentaler', 'bergkäse', 'hüttenkäse', 'buttermilch', 'crème fraîche',
    'saure sahne', 'schmelzkäse', 'reibekäse', 'kochsahne',
  ],
  chilled: [
    'tofu', 'tempeh', 'hummus', 'ready meal', 'fresh pasta', 'pudding', 'tzatziki', 'guacamole', 'dip',
    'falafel', 'deli', 'fertiggericht', 'nudelsalat', 'kartoffelsalat', 'feinkost', 'frische nudeln',
    'maultaschen', 'tortellini', 'ravioli',
  ],
  breakfast: [
    'cereal', 'cereals', 'muesli', 'granola', 'cornflakes', 'oats', 'oatmeal', 'porridge', 'jam', 'jelly',
    'marmalade', 'honey', 'peanut butter', 'nutella', 'spread', 'maple syrup', 'müsli', 'haferflocken',
    'marmelade', 'konfitüre', 'honig', 'erdnussbutter', 'nuss nougat creme', 'aufstrich', 'brotaufstrich',
    'zwieback', 'cerealien', 'ahornsirup',
  ],
  coffee_tea: [
    'coffee', 'espresso', 'coffee beans', 'tea', 'green tea', 'cocoa', 'hot chocolate', 'coffee pads',
    'coffee capsules', 'kaffee', 'kaffeebohnen', 'kaffeepads', 'kapseln', 'tee', 'kakao', 'kräutertee',
    'früchtetee', 'schwarztee', 'grüntee',
  ],
  pasta_rice: [
    'pasta', 'spaghetti', 'penne', 'fusilli', 'macaroni', 'lasagne', 'lasagna', 'noodles', 'rice', 'basmati',
    'couscous', 'quinoa', 'bulgur', 'polenta', 'lentils', 'gnocchi', 'nudeln', 'makkaroni', 'lasagneplatten',
    'reis', 'basmatireis', 'linsen', 'spätzle', 'tagliatelle',
  ],
  baking: [
    'flour', 'sugar', 'brown sugar', 'icing sugar', 'powdered sugar', 'baking powder', 'baking soda',
    'yeast', 'vanilla sugar', 'vanilla extract', 'cocoa powder', 'chocolate chips', 'cornstarch', 'starch',
    'gelatin', 'sprinkles', 'ground almonds', 'mehl', 'zucker', 'puderzucker', 'rohrzucker', 'backpulver',
    'natron', 'hefe', 'trockenhefe', 'vanillezucker', 'vanillinzucker', 'speisestärke', 'stärke', 'gelatine',
    'kakaopulver', 'streusel', 'gemahlene mandeln', 'backmischung',
  ],
  canned: [
    'canned tomatoes', 'chopped tomatoes', 'tomato paste', 'tomato puree', 'passata', 'beans',
    'kidney beans', 'baked beans', 'chickpeas', 'sweetcorn', 'sweet corn', 'corn', 'tuna', 'soup', 'olives',
    'pickles', 'gherkins', 'sauerkraut', 'gehackte tomaten', 'tomatenmark', 'passierte tomaten', 'bohnen',
    'kidneybohnen', 'kichererbsen', 'mais', 'thunfisch', 'suppe', 'oliven', 'gewürzgurken', 'essiggurken',
    'konserve', 'konserven', 'dose',
  ],
  condiments: [
    'salt', 'pepper', 'black pepper', 'spices', 'spice', 'oil', 'olive oil', 'sunflower oil', 'vinegar',
    'balsamic', 'ketchup', 'mustard', 'mayonnaise', 'mayo', 'soy sauce', 'sauce', 'pesto', 'stock', 'broth',
    'bouillon', 'curry', 'paprika powder', 'cinnamon', 'oregano', 'cumin', 'nutmeg', 'chili flakes',
    'tabasco', 'sriracha', 'dressing', 'gravy', 'salz', 'pfeffer', 'gewürz', 'gewürze', 'öl', 'olivenöl',
    'sonnenblumenöl', 'rapsöl', 'essig', 'balsamico', 'senf', 'sojasoße', 'sojasauce', 'soße', 'brühe',
    'gemüsebrühe', 'fond', 'paprikapulver', 'zimt', 'kreuzkümmel', 'muskat', 'chiliflocken',
  ],
  international: [
    'tortilla', 'tortillas', 'wraps', 'taco', 'tacos', 'salsa', 'coconut milk', 'curry paste', 'fish sauce',
    'rice noodles', 'sushi rice', 'nori', 'miso', 'kimchi', 'wasabi', 'tahini', 'naan', 'kokosmilch',
    'currypaste', 'fischsoße', 'reisnudeln', 'sushireis', 'mie nudeln', 'mienudeln', 'glasnudeln', 'tahin',
  ],
  snacks: [
    'chips', 'crisps', 'chocolate', 'candy', 'sweets', 'gummy bears', 'cookies', 'biscuits', 'crackers',
    'popcorn', 'nuts', 'peanuts', 'cashews', 'almonds', 'licorice', 'liquorice', 'nachos', 'muesli bar',
    'cereal bar', 'chocolate bar', 'pretzel sticks', 'schokolade', 'süßigkeiten', 'gummibärchen',
    'fruchtgummi', 'kekse', 'plätzchen', 'salzstangen', 'nüsse', 'erdnüsse', 'mandeln', 'lakritz', 'riegel',
    'müsliriegel', 'bonbons', 'kaugummi', 'pralinen', 'waffeln',
  ],
  drinks: [
    'water', 'sparkling water', 'mineral water', 'juice', 'orange juice', 'soda', 'cola', 'lemonade', 'beer',
    'wine', 'red wine', 'white wine', 'prosecco', 'champagne', 'sparkling wine', 'vodka', 'gin', 'rum',
    'whisky', 'whiskey', 'tonic', 'smoothie', 'iced tea', 'energy drink', 'wasser', 'mineralwasser',
    'sprudel', 'saft', 'orangensaft', 'apfelsaft', 'schorle', 'apfelschorle', 'limo', 'limonade', 'bier',
    'wein', 'rotwein', 'weißwein', 'sekt', 'wodka', 'eistee', 'mate',
  ],
  frozen: [
    'ice cream', 'ice cubes', 'fish fingers', 'fries', 'french fries', 'frozen pizza', 'pizza', 'eis',
    'speiseeis', 'eiscreme', 'fischstäbchen', 'pommes', 'eiswürfel', 'kroketten', 'rahmspinat',
  ],
  household: [
    'toilet paper', 'toilet roll', 'kitchen roll', 'paper towels', 'tissues', 'napkins', 'dish soap',
    'washing up liquid', 'dishwasher tabs', 'dishwasher tablets', 'detergent', 'laundry detergent',
    'fabric softener', 'cleaner', 'sponge', 'sponges', 'trash bags', 'bin bags', 'garbage bags',
    'aluminium foil', 'aluminum foil', 'foil', 'cling film', 'baking paper', 'freezer bags', 'batteries',
    'light bulb', 'candles', 'matches', 'toilettenpapier', 'klopapier', 'küchenrolle', 'taschentücher',
    'servietten', 'spülmittel', 'spülmaschinentabs', 'waschmittel', 'weichspüler', 'reiniger', 'putzmittel',
    'schwamm', 'schwämme', 'müllbeutel', 'müllsäcke', 'alufolie', 'frischhaltefolie', 'backpapier',
    'gefrierbeutel', 'batterien', 'glühbirne', 'kerzen', 'streichhölzer', 'entkalker',
  ],
  personal_care: [
    'shampoo', 'conditioner', 'shower gel', 'soap', 'toothpaste', 'toothbrush', 'deodorant', 'deo', 'razor',
    'razors', 'sunscreen', 'sun cream', 'lotion', 'body lotion', 'hand cream', 'face cream', 'cotton pads',
    'cotton buds', 'tampons', 'sanitary pads', 'plasters', 'band aids', 'painkillers', 'vitamins', 'floss',
    'mouthwash', 'makeup', 'serum', 'spülung', 'duschgel', 'seife', 'zahnpasta', 'zahncreme', 'zahnbürste',
    'rasierer', 'rasierklingen', 'sonnencreme', 'handcreme', 'gesichtscreme', 'wattepads', 'wattestäbchen',
    'binden', 'pflaster', 'schmerztabletten', 'vitamine', 'zahnseide', 'mundspülung',
  ],
  baby: [
    'diapers', 'nappies', 'baby food', 'baby wipes', 'wet wipes', 'formula', 'windeln', 'babynahrung',
    'feuchttücher', 'babybrei',
  ],
  pets: [
    'cat food', 'dog food', 'cat litter', 'pet food', 'dog treats', 'katzenfutter', 'hundefutter',
    'katzenstreu', 'futter', 'tierfutter', 'leckerli',
  ],
};

const exact = new Map<string, string>();
const phraseList: Array<[string, string]> = [];
for (const [key, words] of Object.entries(KEYWORDS)) {
  for (const w of words) {
    const n = normalize(w);
    if (n.includes(' ')) phraseList.push([n, key]);
    else if (!exact.has(n)) exact.set(n, key);
  }
}
const phrases = phraseList.sort((a, b) => b[0].length - a[0].length);
// Compound endings need 3+ letters; shorter keywords ("ei") only match whole words.
const suffixes = [...exact.entries()].filter(([k]) => k.length >= 3).sort((a, b) => b[0].length - a[0].length);

function modifierKey(words: string[]): string | undefined {
  for (const w of words) {
    if (FROZEN_WORDS.has(w) || w.startsWith('tiefkuehl')) return 'frozen';
    if (CANNED_WORDS.has(w) || w.startsWith('dosen')) return 'canned';
  }
  return undefined;
}

/** The word itself, then plural-stripped variants (English -s/-es/-ies, German -n/-en/-e). */
function forms(word: string): string[] {
  const out = [word];
  if (word.length > 4 && word.endsWith('ies')) out.push(word.slice(0, -3) + 'y');
  if (word.length > 3 && word.endsWith('es')) out.push(word.slice(0, -2));
  if (word.length > 3 && word.endsWith('s')) out.push(word.slice(0, -1));
  if (word.length > 4 && word.endsWith('en')) out.push(word.slice(0, -2));
  if (word.length > 3 && word.endsWith('n')) out.push(word.slice(0, -1));
  if (word.length > 3 && word.endsWith('e')) out.push(word.slice(0, -1));
  return [...new Set(out)];
}

function wordKey(word: string): string | undefined {
  const fs = forms(word);
  for (const f of fs) {
    const k = exact.get(f);
    if (k) return k;
  }
  for (const f of fs) {
    const hit = suffixes.find(([k]) => f.length > k.length && f.endsWith(k));
    if (hit) return hit[1];
  }
  return undefined;
}

/** Built-in key for [name], or undefined if nothing matches. */
export function keyFor(name: string): string | undefined {
  const words = normalize(name)
    .split(' ')
    .filter((w) => w.length > 0);
  if (words.length === 0) return undefined;
  const modifier = modifierKey(words);
  if (modifier) return modifier;
  const text = ` ${words.join(' ')} `;
  const phrase = phrases.find(([p]) => text.includes(` ${p} `));
  if (phrase) return phrase[1];
  for (let i = words.length - 1; i >= 0; i--) {
    const k = wordKey(words[i]);
    if (k) return k;
  }
  return undefined;
}
