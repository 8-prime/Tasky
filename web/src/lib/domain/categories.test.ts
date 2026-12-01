import { describe, expect, it } from 'vitest';
import { BUILTIN_KEYS, CategoryIndex } from './categories';
import { KEYWORDS, keyFor, normalize } from './categorizer';
import type { CategoryRow } from './rows';

const drinks: CategoryRow = { id: 'd', name: 'Drinks', key: 'drinks' };
const produce: CategoryRow = { id: 'p', name: 'Fruit & vegetables', key: 'produce' };
const dairy: CategoryRow = { id: 'm', name: 'Dairy & eggs', key: 'dairy' };
const asian: CategoryRow = { id: 'a', name: 'asian' };
const bio: CategoryRow = { id: 'b', name: 'Bio' };
const index = new CategoryIndex([asian, drinks, bio, dairy, produce]);

describe('CategoryIndex', () => {
  it('orders built-ins first, then the household’s own by name', () => {
    expect(index.all).toEqual([produce, dairy, drinks, asian, bio]);
    expect(index.ordered(undefined)).toEqual(index.all);
  });

  it('puts the store layout first, then the rest', () => {
    expect(index.ordered({ id: 's', name: 'Aldi', category_order: ['d', 'gone', 'a', 'd'] })).toEqual([drinks, asian, produce, dairy, bio]);
    expect(index.ordered({ id: 'e', name: 'Empty', category_order: [] })).toEqual(index.all);
  });

  it('lets a hand-picked category win unless it was deleted', () => {
    expect(index.of({ id: '1', name: 'Vollmilch' })).toEqual({ category: dairy, automatic: true });
    expect(index.of({ id: '2', name: 'Vollmilch', category_id: drinks.id })).toEqual({ category: drinks, automatic: false });
    expect(index.of({ id: '3', name: 'Milk', category_id: 'gone' })).toEqual({ category: dairy, automatic: true });
    // Automatic only maps to built-in categories the household still has.
    expect(index.of({ id: '4', name: 'Bread' }).category).toBeUndefined();
  });
});

describe('Categorizer', () => {
  const expectKeys = (expected: string | undefined, ...names: string[]) => {
    for (const name of names) expect(keyFor(name), name).toBe(expected);
  };

  it('knows English names', () => {
    expectKeys('produce', 'Apples', 'tomatoes', 'Cherry tomatoes', 'Red onion', 'berries', 'Bell pepper', 'peppers');
    expectKeys('dairy', 'Milk', 'Oat milk', 'chocolate milk', 'Greek yogurt', 'Eggs', 'Cream cheese', 'butter');
    expectKeys('snacks', 'Milk chocolate', 'Salted peanuts', 'Licorice');
    expectKeys('breakfast', 'Peanut butter', 'Honey', 'Muesli');
    expectKeys('pasta_rice', 'Basmati rice', 'Spaghetti', 'Noodles');
    expectKeys('condiments', 'Olive oil', 'Salt', 'pepper', 'Soy sauce');
    expectKeys('household', 'Toilet paper', 'Aluminium foil', 'Dish soap');
    expectKeys('personal_care', 'Toothpaste', 'Hand cream', 'Sun cream');
    expectKeys('frozen', 'Frozen peas', 'Ice cream', 'Pizza');
    expectKeys('canned', 'Canned tomatoes', 'Chickpeas', 'Tuna');
    expectKeys('drinks', 'Orange juice', 'Sparkling water', 'Red wine');
    expectKeys('coffee_tea', 'Green tea', 'Coffee beans');
    expectKeys('pets', 'Cat food');
  });

  it('knows German names and compounds', () => {
    expectKeys('produce', 'Äpfel', 'Tomaten', 'Kartoffeln', 'Bananen', 'Rote Bete', 'Eisbergsalat', 'Frühlingszwiebeln');
    expectKeys('dairy', 'Vollmilch', 'Hafermilch', 'Bio-Vollmilch', 'Schlagsahne', 'Eier', 'Käse', 'Kaese', 'Kräuterbutter', 'Crème fraîche');
    expectKeys('meat_fish', 'Rinderhackfleisch', 'Hähnchenbrustfilet', 'Räucherlachs', 'Kochschinken');
    expectKeys('bakery', 'Vollkornbrot', 'Brötchen', 'Laugenbrezel');
    expectKeys('snacks', 'Milchschokolade', 'Butterkekse', 'Schokoriegel', 'Gummibärchen');
    expectKeys('breakfast', 'Erdnussbutter', 'Nuss-Nougat-Creme', 'Haferflocken');
    expectKeys('pasta_rice', 'Reis', 'Milchreis', 'Spätzle');
    expectKeys('frozen', 'Eis', 'Vanilleeis', 'TK Erbsen', 'Tiefkühlpizza', 'Fischstäbchen');
    expectKeys('canned', 'Dosentomaten', 'Passierte Tomaten', 'Tomatenmark', 'Thunfisch', 'Kichererbsen');
    expectKeys('condiments', 'Olivenöl', 'Meersalz', 'Paprikapulver', 'Gemüsebrühe', 'Sojasoße');
    expectKeys('drinks', 'Mineralwasser', 'Apfelsaft', 'Multivitaminsaft', 'Glühwein', 'Apfelschorle');
    expectKeys('coffee_tea', 'Kaffee', 'Pfefferminztee');
    expectKeys('baking', 'Weizenmehl', 'Puderzucker', 'Backpulver', 'Trockenhefe');
    expectKeys('household', 'Toilettenpapier', 'Spülmittel', 'Müllbeutel', 'Backpapier');
    expectKeys('personal_care', 'Zahnpasta', 'Duschgel', 'Sonnencreme');
    expectKeys('baby', 'Windeln');
    expectKeys('pets', 'Katzenfutter');
  });

  it('leaves unknown names uncategorized', () => {
    expectKeys(undefined, '', '  ', 'Thingamajig', 'Geschenk für Oma', '123');
  });

  it('only uses built-in keys, and keywords are unambiguous', () => {
    expect(new Set(Object.keys(KEYWORDS))).toEqual(new Set(BUILTIN_KEYS));
    const seen = new Map<string, string>();
    for (const [key, words] of Object.entries(KEYWORDS)) {
      for (const w of words) {
        const n = normalize(w);
        const other = seen.get(n);
        seen.set(n, key);
        expect(other === undefined || other === key, `"${w}" is in both ${other} and ${key}`).toBe(true);
      }
    }
  });

  it('normalizes', () => {
    expect(normalize('Käse')).toBe('kaese');
    expect(normalize('Crème fraîche')).toBe('creme fraiche');
    expect(normalize('Nuss-Nougat-Creme')).toBe('nuss nougat creme');
    expect(normalize('Soße')).toBe('sosse');
  });
});
