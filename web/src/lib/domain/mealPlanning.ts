import { contributionId } from '../sync/uuids';
import type { ItemRow, MealIngredientRow, MealRow, PlanEntryRow } from './rows';

/** A contribution "add to list" would create, shown in the review list before adding. */
export interface ProposedContribution {
  /** Deterministic: uuidv5("<plan_entry_id>:<meal_ingredient_id>"). */
  id: string;
  planEntryId: string;
  ingredientId: string;
  itemId: string;
  itemName: string;
  amount: number | undefined;
  unit: string | undefined;
  note: string | undefined;
  mealName: string;
  date: string;
}

export const SLOTS = ['breakfast', 'lunch', 'dinner'] as const;

export function slotOrder(slot: string): number {
  return slot === 'breakfast' ? 0 : slot === 'lunch' ? 1 : 2;
}

/** `servings ?? (household meal ? member count : 1)`. */
export function servings(entry: PlanEntryRow, memberCount: number): number {
  return entry.servings ?? (entry.owner_user_id == null ? Math.max(memberCount, 1) : 1);
}

/**
 * Contributions for the given plan entries: one per ingredient of each entry's meal,
 * scaled by `servings / meal.default_servings`. Entries without a catalog meal add nothing.
 */
export function propose(
  entries: PlanEntryRow[],
  meals: Map<string, MealRow>,
  ingredientsByMeal: Map<string, MealIngredientRow[]>,
  items: Map<string, ItemRow>,
  memberCount: number,
): ProposedContribution[] {
  const sorted = [...entries].sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : slotOrder(a.slot) - slotOrder(b.slot)));
  return sorted.flatMap((entry) => {
    const meal = entry.meal_id == null ? undefined : meals.get(entry.meal_id);
    if (!meal) return [];
    const n = servings(entry, memberCount);
    return (ingredientsByMeal.get(meal.id) ?? []).flatMap((ing) => {
      const item = items.get(ing.item_id);
      if (!item) return [];
      return [
        {
          id: contributionId(entry.id, ing.id),
          planEntryId: entry.id,
          ingredientId: ing.id,
          itemId: ing.item_id,
          itemName: item.name,
          amount: ing.amount == null ? undefined : (ing.amount * n) / Math.max(meal.default_servings, 1),
          unit: ing.unit && ing.unit.trim() !== '' ? ing.unit : item.default_unit,
          note: ing.note,
          mealName: meal.name,
          date: entry.date,
        },
      ];
    });
  });
}

/**
 * Contributions for cooking [meal] on its own (not from a plan entry), scaled to [n] servings.
 * They have no plan entry, so [newId] gives each a fresh id and adding twice adds twice.
 */
export function proposeForMeal(
  meal: MealRow,
  ingredients: MealIngredientRow[],
  items: Map<string, ItemRow>,
  n: number,
  newId: () => string,
): ProposedContribution[] {
  return ingredients.flatMap((ing) => {
    const item = items.get(ing.item_id);
    if (!item) return [];
    return [
      {
        id: newId(),
        planEntryId: '',
        ingredientId: ing.id,
        itemId: ing.item_id,
        itemName: item.name,
        amount: ing.amount == null ? undefined : (ing.amount * n) / Math.max(meal.default_servings, 1),
        unit: ing.unit && ing.unit.trim() !== '' ? ing.unit : item.default_unit,
        note: ing.note,
        mealName: meal.name,
        date: '',
      },
    ];
  });
}
