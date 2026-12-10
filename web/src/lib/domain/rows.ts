import type {
  CategoryData,
  ContributionData,
  ExpenseData,
  ExpenseLineData,
  ItemData,
  ListData,
  ListEntryData,
  MealData,
  MealIngredientData,
  PlanEntryData,
  StoreData,
} from '../api/tasky-api';

/** A synced entity's data together with its id, as the UI uses it. */
export type Row<T> = T & { id: string };

export type ItemRow = Row<ItemData>;
export type CategoryRow = Row<CategoryData>;
export type StoreRow = Row<StoreData>;
export type ListRow = Row<ListData>;
export type ListEntryRow = Row<ListEntryData>;
export type ContributionRow = Row<ContributionData>;
export type MealRow = Row<MealData>;
export type MealIngredientRow = Row<MealIngredientData>;
export type PlanEntryRow = Row<PlanEntryData>;
export type ExpenseRow = Row<ExpenseData>;
export type ExpenseLineRow = Row<ExpenseLineData>;
