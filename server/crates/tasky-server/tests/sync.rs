mod common;

use common::*;
use tasky_api::*;
use uuid::Uuid;

#[tokio::test]
async fn contributions_add_up_and_check_off_independently() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let list = default_list(&s.snapshot(&anna).await);

    let pasta = Uuid::now_v7();
    let lasagne = Uuid::now_v7();
    let salad = Uuid::now_v7();
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(pasta, item("Pasta")),
                anna.op(lasagne, contribution(list, pasta, 500.0, "g", None)),
                anna.op(salad, contribution(list, pasta, 250.0, "g", None)),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Bob checks off both contributions on the "Pasta" line...
    s.sync(
        &bob,
        0,
        vec![
            bob.op(
                lasagne,
                OpAction::SetContribution(ContributionField::Purchased(true)),
            ),
            bob.op(
                salad,
                OpAction::SetContribution(ContributionField::Purchased(true)),
            ),
        ],
    )
    .await;
    // ...while Anna adds another meal's pasta. Only that one stays open.
    let pesto = Uuid::now_v7();
    s.sync(
        &anna,
        0,
        vec![anna.op(pesto, contribution(list, pasta, 200.0, "g", None))],
    )
    .await;

    let snap = s.snapshot(&anna).await;
    let open: f64 = snap
        .iter()
        .filter(|e| e.data.kind() == EntityKind::Contribution)
        .map(as_contribution)
        .filter(|c| c.item_id == pasta && !c.purchased && !c.archived)
        .filter_map(|c| c.amount)
        .sum();
    assert_eq!(open, 200.0);
    let checked = as_contribution(find(&snap, lasagne).unwrap());
    assert!(checked.purchased);
    assert_eq!(
        checked.purchased_by,
        Some(bob.user.id),
        "server sets purchased_by"
    );
}

#[tokio::test]
async fn concurrent_edits_to_different_fields_both_survive() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let list = default_list(&s.snapshot(&anna).await);
    let milk = Uuid::now_v7();
    let c = Uuid::now_v7();
    s.sync(
        &anna,
        0,
        vec![
            anna.op(milk, item("Milk")),
            anna.op(c, contribution(list, milk, 1.0, "l", None)),
        ],
    )
    .await;

    // Both edit offline, then sync in either order.
    let bob_check = bob.op(
        c,
        OpAction::SetContribution(ContributionField::Purchased(true)),
    );
    let anna_amount = anna.op(
        c,
        OpAction::SetContribution(ContributionField::Amount(Some(2.0))),
    );
    s.sync(&bob, 0, vec![bob_check]).await;
    s.sync(&anna, 0, vec![anna_amount]).await;

    let snap = s.snapshot(&bob).await;
    let contrib = as_contribution(find(&snap, c).unwrap());
    assert!(contrib.purchased);
    assert_eq!(contrib.amount, Some(2.0));
}

#[tokio::test]
async fn stale_writes_lose_regardless_of_arrival_order() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let milk = Uuid::now_v7();
    s.sync(&anna, 0, vec![anna.op(milk, item("Milk"))]).await;

    let now = chrono::Utc::now().timestamp_millis();
    let older = Op {
        entity_id: milk,
        hlc: hlc_at(now - 60_000, 0, "bob"),
        action: OpAction::SetItem(ItemField::Name("Oat milk (old edit)".into())),
    };
    let newer = Op {
        entity_id: milk,
        hlc: hlc_at(now, 0, "anna"),
        action: OpAction::SetItem(ItemField::Name("Oat milk".into())),
    };
    s.sync(&anna, 0, vec![newer.clone()]).await;
    let before = s.sync(&bob, 0, vec![]).await.cursor;
    // Bob was offline: his older edit arrives last but must not win, and must not
    // produce a change.
    let res = s.sync(&bob, before, vec![older]).await;
    assert!(res.rejected.is_empty());
    assert!(res.changes.is_empty());
    // Re-sending an applied op is a no-op too.
    let res = s.sync(&anna, before, vec![newer]).await;
    assert!(res.changes.is_empty());

    let snap = s.snapshot(&anna).await;
    assert_eq!(as_item(find(&snap, milk).unwrap()).name, "Oat milk");
}

#[tokio::test]
async fn deletes_are_tombstones_and_newer_creates_revive() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let list = default_list(&s.snapshot(&anna).await);
    let eggs = Uuid::now_v7();
    let c = Uuid::now_v7();
    let create = anna.op(c, contribution(list, eggs, 6.0, "pcs", None));
    s.sync(&anna, 0, vec![anna.op(eggs, item("Eggs")), create.clone()])
        .await;
    let cursor = s.sync(&anna, 0, vec![]).await.cursor;

    s.sync(
        &anna,
        0,
        vec![anna.op(c, OpAction::Delete(EntityKind::Contribution))],
    )
    .await;
    // Incremental sync reports the tombstone; a full sync omits it.
    let res = s.sync(&anna, cursor, vec![]).await;
    assert!(find(&res.changes, c).unwrap().deleted);
    assert!(find(&s.snapshot(&anna).await, c).is_none());

    // Updates to deleted entities and stale re-creates are ignored.
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(
                    c,
                    OpAction::SetContribution(ContributionField::Amount(Some(12.0))),
                ),
                create,
            ],
        )
        .await;
    assert!(res.rejected.is_empty());
    assert!(find(&s.snapshot(&anna).await, c).is_none());

    // A newer create brings it back (e.g. adding the same planned meal again).
    s.sync(
        &anna,
        0,
        vec![anna.op(c, contribution(list, eggs, 6.0, "pcs", None))],
    )
    .await;
    assert!(find(&s.snapshot(&anna).await, c).is_some());
}

/// How the apps undo a delete: they write the entities alive again with newer clocks, parents
/// first, in the reverse order of the delete.
#[tokio::test]
async fn undoing_a_cascading_delete_revives_everything() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let list = Uuid::now_v7();
    let socks = Uuid::now_v7();
    let charger = Uuid::now_v7();
    let list_data = EntityData::List(ListData {
        name: "Packing".into(),
        kind: Some(ListKind::Checklist),
        body: None,
    });
    let entry = |text: &str, checked: bool| {
        EntityData::ListEntry(ListEntryData {
            list_id: list,
            text: text.into(),
            checked,
            checked_by: None,
        })
    };
    s.sync(
        &anna,
        0,
        vec![
            anna.op(list, OpAction::Create(list_data.clone())),
            anna.op(socks, OpAction::Create(entry("Socks", false))),
            anna.op(charger, OpAction::Create(entry("Charger", true))),
        ],
    )
    .await;
    let cursor = s.sync(&bob, 0, vec![]).await.cursor;

    // Delete the list with its entries, then undo; both may reach the server in one request.
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(socks, OpAction::Delete(EntityKind::ListEntry)),
                anna.op(charger, OpAction::Delete(EntityKind::ListEntry)),
                anna.op(list, OpAction::Delete(EntityKind::List)),
                anna.op(list, OpAction::Create(list_data)),
                anna.op(charger, OpAction::Create(entry("Charger", true))),
                anna.op(socks, OpAction::Create(entry("Socks", false))),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Another device sees everything alive, with the old values.
    let res = s.sync(&bob, cursor, vec![]).await;
    for id in [list, socks, charger] {
        assert!(!find(&res.changes, id).unwrap().deleted);
    }
    let snap = s.snapshot(&bob).await;
    let EntityData::ListEntry(c) = &find(&snap, charger).unwrap().data else {
        panic!("not an entry")
    };
    assert!(c.checked);
    assert_eq!(c.checked_by, Some(anna.user.id));
}

#[tokio::test]
async fn duplicate_items_are_merged_into_one() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let list = default_list(&s.snapshot(&anna).await);

    // Both add "Milk" while offline, each under their own ID.
    let anna_milk = Uuid::now_v7();
    let bob_milk = Uuid::now_v7();
    let bob_c = Uuid::now_v7();
    s.sync(&anna, 0, vec![anna.op(anna_milk, item("Milk"))])
        .await;
    let res = s
        .sync(
            &bob,
            0,
            vec![
                bob.op(bob_milk, item("  milk ")),
                bob.op(bob_c, contribution(list, bob_milk, 1.0, "l", None)),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    assert_eq!(res.aliases.len(), 1);
    assert_eq!(
        (res.aliases[0].alias_id, res.aliases[0].target_id),
        (bob_milk, anna_milk)
    );

    let snap = s.snapshot(&anna).await;
    let items: Vec<_> = snap
        .iter()
        .filter(|e| e.data.kind() == EntityKind::Item)
        .collect();
    assert_eq!(items.len(), 1);
    assert_eq!(
        as_contribution(find(&snap, bob_c).unwrap()).item_id,
        anna_milk
    );

    // Later ops that still use the alias ID reach the real item.
    s.sync(
        &bob,
        0,
        vec![bob.op(
            bob_milk,
            OpAction::SetItem(ItemField::Category(Some("Dairy".into()))),
        )],
    )
    .await;
    let snap = s.snapshot(&anna).await;
    assert_eq!(
        as_item(find(&snap, anna_milk).unwrap()).category.as_deref(),
        Some("Dairy")
    );
}

#[tokio::test]
async fn invalid_ops_are_rejected_individually() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let list = default_list(&s.snapshot(&anna).await);
    let future = hlc_at(chrono::Utc::now().timestamp_millis() + 3_600_000, 0, "n");

    let good = Uuid::now_v7();
    let ops = vec![
        Op {
            entity_id: Uuid::now_v7(),
            hlc: "garbage".into(),
            action: item("A"),
        },
        Op {
            entity_id: Uuid::now_v7(),
            hlc: future,
            action: item("B"),
        },
        anna.op(Uuid::now_v7(), item("   ")),
        anna.op(
            Uuid::now_v7(),
            contribution(list, Uuid::now_v7(), 1.0, "g", None),
        ),
        anna.op(list, OpAction::SetItem(ItemField::Name("x".into()))),
        anna.op(
            Uuid::now_v7(),
            OpAction::SetList(ListField::Name("x".into())),
        ),
        anna.op(good, item("Bread")),
        anna.op(Uuid::now_v7(), contribution(list, good, -1.0, "g", None)),
        anna.op(
            Uuid::now_v7(),
            OpAction::Create(EntityData::PlanEntry(PlanEntryData {
                date: "2026-02-30".into(),
                slot: MealSlot::Dinner,
                owner_user_id: None,
                meal_id: None,
                free_text: Some("Pizza".into()),
                servings: None,
                note: None,
            })),
        ),
        anna.op(
            Uuid::now_v7(),
            OpAction::Create(EntityData::PlanEntry(PlanEntryData {
                date: "2026-02-03".into(),
                slot: MealSlot::Dinner,
                owner_user_id: Some(Uuid::now_v7()),
                meal_id: None,
                free_text: Some("Pizza".into()),
                servings: None,
                note: None,
            })),
        ),
    ];
    let res = s.sync(&anna, 0, ops).await;
    let codes: Vec<_> = res.rejected.iter().map(|r| (r.index, r.code)).collect();
    assert_eq!(
        codes,
        [
            (0, RejectCode::InvalidHlc),
            (1, RejectCode::ClockSkew),
            (2, RejectCode::Validation),
            (3, RejectCode::InvalidReference),
            (4, RejectCode::KindMismatch),
            (5, RejectCode::NotFound),
            (7, RejectCode::Validation),
            (8, RejectCode::Validation),
            (9, RejectCode::InvalidReference),
        ]
    );
    // The valid op in the middle was still applied.
    assert!(find(&s.snapshot(&anna).await, good).is_some());
}

#[tokio::test]
async fn meal_planning_flow() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let list = default_list(&s.snapshot(&anna).await);

    let (meal, tomato, ing) = (Uuid::now_v7(), Uuid::now_v7(), Uuid::now_v7());
    let (household_dinner, bobs_lunch) = (Uuid::now_v7(), Uuid::now_v7());
    let plan = |owner, slot| {
        OpAction::Create(EntityData::PlanEntry(PlanEntryData {
            date: "2026-11-09".into(),
            slot,
            owner_user_id: owner,
            meal_id: Some(meal),
            free_text: None,
            servings: Some(2),
            note: None,
        }))
    };
    let contribution_id = Uuid::new_v5(
        &CONTRIBUTION_NAMESPACE,
        format!("{household_dinner}:{ing}").as_bytes(),
    );
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(tomato, item("Tomatoes")),
                anna.op(
                    meal,
                    OpAction::Create(EntityData::Meal(MealData {
                        name: "Shakshuka".into(),
                        default_servings: 2,
                        ..Default::default()
                    })),
                ),
                anna.op(
                    ing,
                    OpAction::Create(EntityData::MealIngredient(MealIngredientData {
                        meal_id: meal,
                        item_id: tomato,
                        amount: Some(400.0),
                        unit: Some("g".into()),
                        note: None,
                        section: None,
                    })),
                ),
                anna.op(household_dinner, plan(None, MealSlot::Dinner)),
                anna.op(bobs_lunch, plan(Some(bob.user.id), MealSlot::Lunch)),
                anna.op(
                    contribution_id,
                    contribution(list, tomato, 400.0, "g", Some(household_dinner)),
                ),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Bob adds the same planned meal to the list at the same time: same deterministic ID,
    // so it isn't counted twice.
    let res = s
        .sync(
            &bob,
            0,
            vec![bob.op(
                contribution_id,
                contribution(list, tomato, 400.0, "g", Some(household_dinner)),
            )],
        )
        .await;
    assert!(res.rejected.is_empty());
    let contributions = s
        .snapshot(&bob)
        .await
        .into_iter()
        .filter(|e| e.data.kind() == EntityKind::Contribution)
        .count();
    assert_eq!(contributions, 1);
}

#[tokio::test]
async fn pagination_and_cursor() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ops = (0..7)
        .map(|i| anna.op(Uuid::now_v7(), item(&format!("Item {i}"))))
        .collect();
    s.sync(&anna, 0, ops).await;

    let mut since = 0;
    let mut pages = 0;
    let mut seen = 0;
    loop {
        let res = s.try_sync(&anna, since, vec![], Some(3)).await.unwrap();
        pages += 1;
        seen += res.changes.len();
        assert!(res.changes.iter().all(|e| e.seq > since));
        since = res.cursor;
        if !res.has_more {
            break;
        }
    }
    // 7 items + default list + built-in categories, 3 per page.
    let total = 8 + BUILTIN_CATEGORIES.len();
    assert_eq!((pages, seen), (total.div_ceil(3), total));
    let res = s.sync(&anna, since, vec![]).await;
    assert!(res.changes.is_empty() && !res.has_more && !res.full_resync);
}

#[tokio::test]
async fn cursor_ahead_of_server_forces_full_resync() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let res = s.sync(&anna, 9_999, vec![]).await;
    assert!(res.full_resync);
    assert_eq!(res.changes.len(), 1 + BUILTIN_CATEGORIES.len());
}

/// Last-writer-wins must give the same result no matter the order ops arrive in.
#[tokio::test]
async fn final_state_is_independent_of_arrival_order() {
    use rand::{SeedableRng, seq::SliceRandom};

    let mut rng = rand::rngs::StdRng::seed_from_u64(7);
    for round in 0..5 {
        let base = chrono::Utc::now().timestamp_millis() - 100_000;
        let items: Vec<Uuid> = (0..3).map(|_| Uuid::now_v7()).collect();
        let mut ops = Vec::new();
        for (i, id) in items.iter().enumerate() {
            ops.push(Op {
                entity_id: *id,
                hlc: hlc_at(base, 0, "a"),
                action: item(&format!("item {i}")),
            });
        }
        // Random field updates and deletes with random timestamps from several "devices".
        let mut counter = 0;
        for _ in 0..40 {
            use rand::RngExt;
            let id = items[rng.random_range(0..items.len())];
            let node = ["a", "b", "c"][rng.random_range(0..3)];
            counter += 1;
            let hlc = hlc_at(base + rng.random_range(1..50_000), counter, node);
            let action = match rng.random_range(0..10) {
                0 => OpAction::Delete(EntityKind::Item),
                1 => item(&format!("revived {counter}")),
                2..=5 => OpAction::SetItem(ItemField::Category(Some(format!("cat {counter}")))),
                _ => OpAction::SetItem(ItemField::DefaultUnit(Some(format!("u{counter}")))),
            };
            ops.push(Op {
                entity_id: id,
                hlc,
                action,
            });
        }

        let mut results = Vec::new();
        for _ in 0..3 {
            let s = TestServer::start().await;
            let anna = s.create_household("anna").await;
            // Creates must arrive first (a client never sends updates before its create).
            let (creates, rest) = ops.split_at(items.len());
            let mut shuffled = creates.to_vec();
            let mut tail = rest.to_vec();
            tail.shuffle(&mut rng);
            shuffled.extend(tail);
            for chunk in shuffled.chunks(7) {
                let res = s.sync(&anna, 0, chunk.to_vec()).await;
                assert!(res.rejected.is_empty(), "{:?}", res.rejected);
            }
            let state: Vec<_> = s
                .snapshot(&anna)
                .await
                .into_iter()
                .filter(|e| e.data.kind() == EntityKind::Item)
                .map(|e| (e.id, e.data))
                .collect();
            results.push(state);
        }
        assert_eq!(results[0], results[1], "round {round}");
        assert_eq!(results[1], results[2], "round {round}");
    }
}

fn new_list(name: &str, kind: ListKind) -> OpAction {
    OpAction::Create(EntityData::List(ListData {
        name: name.into(),
        kind: Some(kind),
        body: None,
    }))
}

fn entry(list: Uuid, text: &str) -> OpAction {
    OpAction::Create(EntityData::ListEntry(ListEntryData {
        list_id: list,
        text: text.into(),
        checked: false,
        checked_by: Some(Uuid::now_v7()), // ignored: server-owned
    }))
}

#[tokio::test]
async fn default_list_is_a_grocery_list() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let snap = s.snapshot(&anna).await;
    // The snapshot also holds the built-in categories, in no fixed order, so look the list up.
    let lists: Vec<_> = snap
        .iter()
        .filter_map(|e| match &e.data {
            EntityData::List(l) => Some(l),
            _ => None,
        })
        .collect();
    assert_eq!(lists.len(), 1, "{lists:?}");
    assert_eq!(lists[0].kind, Some(ListKind::Grocery));
}

#[tokio::test]
async fn checklist_entries_sync_and_record_who_checked() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let (list, e1, e2) = (Uuid::now_v7(), Uuid::now_v7(), Uuid::now_v7());
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(list, new_list("Weekend", ListKind::Checklist)),
                anna.op(e1, entry(list, "Call plumber")),
                anna.op(e2, entry(list, "Water plants")),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Concurrent: Bob checks an entry while Anna renames it; both survive.
    s.sync(
        &bob,
        0,
        vec![bob.op(e1, OpAction::SetListEntry(ListEntryField::Checked(true)))],
    )
    .await;
    s.sync(
        &anna,
        0,
        vec![anna.op(
            e1,
            OpAction::SetListEntry(ListEntryField::Text("Call the plumber".into())),
        )],
    )
    .await;

    let snap = s.snapshot(&anna).await;
    let EntityData::ListEntry(e) = &find(&snap, e1).unwrap().data else {
        panic!()
    };
    assert!(e.checked);
    assert_eq!(e.checked_by, Some(bob.user.id));
    assert_eq!(e.text, "Call the plumber");
    let EntityData::ListEntry(e) = &find(&snap, e2).unwrap().data else {
        panic!()
    };
    assert_eq!(e.checked_by, None, "client-sent checked_by is ignored");

    // Checklist entries don't touch the grocery item catalog.
    assert!(!snap.iter().any(|e| e.data.kind() == EntityKind::Item));

    // Unchecking clears checked_by; deleting removes the entry.
    s.sync(
        &bob,
        0,
        vec![
            bob.op(e1, OpAction::SetListEntry(ListEntryField::Checked(false))),
            bob.op(e2, OpAction::Delete(EntityKind::ListEntry)),
        ],
    )
    .await;
    let snap = s.snapshot(&anna).await;
    let EntityData::ListEntry(e) = &find(&snap, e1).unwrap().data else {
        panic!()
    };
    assert_eq!((e.checked, e.checked_by), (false, None));
    assert!(find(&snap, e2).is_none());

    // Entries must reference a list in this household and have text.
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(Uuid::now_v7(), entry(Uuid::now_v7(), "orphan")),
                anna.op(Uuid::now_v7(), entry(list, "  ")),
            ],
        )
        .await;
    let codes: Vec<_> = res.rejected.iter().map(|r| r.code).collect();
    assert_eq!(
        codes,
        [RejectCode::InvalidReference, RejectCode::Validation]
    );
}

#[tokio::test]
async fn notes_store_text_with_last_writer_wins() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let note = Uuid::now_v7();
    s.sync(
        &anna,
        0,
        vec![anna.op(note, new_list("Ideas", ListKind::Note))],
    )
    .await;

    let now = chrono::Utc::now().timestamp_millis();
    let older = Op {
        entity_id: note,
        hlc: hlc_at(now - 1000, 0, "anna"),
        action: OpAction::SetList(ListField::Body(Some("first draft".into()))),
    };
    let newer = Op {
        entity_id: note,
        hlc: hlc_at(now, 0, "bob"),
        action: OpAction::SetList(ListField::Body(Some(
            "Paint the hallway\nFix the bike".into(),
        ))),
    };
    s.sync(&bob, 0, vec![newer]).await;
    s.sync(&anna, 0, vec![older]).await;

    let snap = s.snapshot(&anna).await;
    let EntityData::List(l) = &find(&snap, note).unwrap().data else {
        panic!()
    };
    assert_eq!(l.kind, Some(ListKind::Note));
    assert_eq!(l.body.as_deref(), Some("Paint the hallway\nFix the bike"));
}

#[tokio::test]
async fn lists_from_older_clients_default_to_no_kind() {
    // An older app sends a list without `kind`/`body`; it's accepted and stored as-is
    // (clients treat a missing kind as grocery).
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let list = Uuid::now_v7();
    let body = serde_json::json!({
        "since": 0,
        "ops": [{
            "entity_id": list,
            "hlc": anna.hlc(),
            "action": {"type": "create", "value": {"type": "list", "value": {"name": "Old app list"}}}
        }]
    });
    let res: SyncResponse = s
        .post(
            Some(&anna.token),
            &format!("/households/{}/sync", anna.household),
            &body,
        )
        .await
        .unwrap();
    assert!(res.rejected.is_empty());
    let EntityData::List(l) = &find(&res.changes, list).unwrap().data else {
        panic!()
    };
    assert_eq!((l.kind, l.body.as_deref()), (None, None));
}

fn as_meal(e: &Entity) -> &MealData {
    match &e.data {
        EntityData::Meal(m) => m,
        other => panic!("not a meal: {other:?}"),
    }
}

#[tokio::test]
async fn recipe_fields_sync_field_by_field() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let (meal, flour, ing) = (Uuid::now_v7(), Uuid::now_v7(), Uuid::now_v7());
    let recipe = MealData {
        name: "Pizza".into(),
        default_servings: 4,
        steps: vec![
            RecipeStep {
                text: "Knead for 10 minutes.".into(),
                section: Some("Dough".into()),
            },
            RecipeStep {
                text: "Bake at 250 °C.".into(),
                section: None,
            },
        ],
        prep_minutes: Some(30),
        cook_minutes: Some(12),
        image_url: Some("https://example.com/pizza.jpg".into()),
        tags: vec!["weekend".into()],
        course: vec!["Main".into(), "Baking".into()],
        cuisine: Some("Italian".into()),
        diets: vec![Diet::Vegetarian],
        difficulty: Some(RecipeDifficulty::Medium),
        ..Default::default()
    };
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(flour, item("Flour")),
                anna.op(meal, OpAction::Create(EntityData::Meal(recipe.clone()))),
                anna.op(
                    ing,
                    OpAction::Create(EntityData::MealIngredient(MealIngredientData {
                        meal_id: meal,
                        item_id: flour,
                        amount: Some(500.0),
                        unit: Some("g".into()),
                        note: None,
                        section: Some("Dough".into()),
                    })),
                ),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    let snap = s.snapshot(&bob).await;
    assert_eq!(as_meal(find(&snap, meal).unwrap()), &recipe);
    let EntityData::MealIngredient(i) = &find(&snap, ing).unwrap().data else {
        panic!()
    };
    assert_eq!(i.section.as_deref(), Some("Dough"));

    // Concurrent edits of different recipe fields both survive; steps are replaced whole.
    let steps = vec![RecipeStep {
        text: "Order in.".into(),
        section: None,
    }];
    s.sync(
        &anna,
        0,
        vec![
            anna.op(meal, OpAction::SetMeal(MealField::Steps(steps.clone()))),
            anna.op(
                ing,
                OpAction::SetMealIngredient(MealIngredientField::Section(None)),
            ),
        ],
    )
    .await;
    s.sync(
        &bob,
        0,
        vec![
            bob.op(meal, OpAction::SetMeal(MealField::CookMinutes(None))),
            bob.op(
                meal,
                OpAction::SetMeal(MealField::Diets(vec![Diet::Vegan, Diet::DairyFree])),
            ),
            bob.op(
                meal,
                OpAction::SetMeal(MealField::Difficulty(Some(RecipeDifficulty::Hard))),
            ),
            bob.op(meal, OpAction::SetMeal(MealField::Tags(vec![]))),
        ],
    )
    .await;
    let snap = s.snapshot(&anna).await;
    assert_eq!(
        as_meal(find(&snap, meal).unwrap()),
        &MealData {
            steps,
            cook_minutes: None,
            diets: vec![Diet::Vegan, Diet::DairyFree],
            difficulty: Some(RecipeDifficulty::Hard),
            tags: vec![],
            ..recipe
        }
    );
    let EntityData::MealIngredient(i) = &find(&snap, ing).unwrap().data else {
        panic!()
    };
    assert_eq!(i.section, None);

    // Invalid recipe fields are refused.
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(meal, OpAction::SetMeal(MealField::PrepMinutes(Some(-5)))),
                anna.op(
                    meal,
                    OpAction::SetMeal(MealField::Steps(vec![RecipeStep {
                        text: " ".into(),
                        section: None,
                    }])),
                ),
                anna.op(
                    meal,
                    OpAction::SetMeal(MealField::Diets(vec![Diet::Vegan, Diet::Vegan])),
                ),
            ],
        )
        .await;
    let codes: Vec<_> = res.rejected.iter().map(|r| (r.index, r.code)).collect();
    assert_eq!(
        codes,
        [
            (0, RejectCode::Validation),
            (1, RejectCode::Validation),
            (2, RejectCode::Validation)
        ]
    );
}

#[tokio::test]
async fn meals_stored_before_recipes_still_decode() {
    // A meal and ingredient written by a version 2 server: no recipe fields in the stored JSON.
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let (meal, flour, ing) = (Uuid::now_v7(), Uuid::now_v7(), Uuid::now_v7());
    let body = serde_json::json!({
        "since": 0,
        "ops": [
            {"entity_id": flour, "hlc": anna.hlc(), "action": {"type": "create", "value": {"type": "item", "value": {"name": "Flour"}}}},
            {"entity_id": meal, "hlc": anna.hlc(), "action": {"type": "create", "value": {"type": "meal", "value": {"name": "Bread", "default_servings": 1}}}},
            {"entity_id": ing, "hlc": anna.hlc(), "action": {"type": "create", "value": {"type": "meal_ingredient", "value": {"meal_id": meal, "item_id": flour, "amount": 500.0}}}}
        ]
    });
    let res: SyncResponse = s
        .post(
            Some(&anna.token),
            &format!("/households/{}/sync", anna.household),
            &body,
        )
        .await
        .unwrap();
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    // Strip what the server filled in, so the rows look like old ones.
    for (id, sql) in [
        (
            meal,
            "UPDATE entities SET data = json_remove(data, '$.steps', '$.prep_minutes', \
             '$.cook_minutes', '$.image_url', '$.tags', '$.course', '$.cuisine', '$.diets', \
             '$.difficulty') WHERE id = ?",
        ),
        (
            ing,
            "UPDATE entities SET data = json_remove(data, '$.section') WHERE id = ?",
        ),
    ] {
        sqlx::query(sql)
            .bind(id.to_string())
            .execute(&s.state.db.write)
            .await
            .unwrap();
    }
    let raw: String = sqlx::query_scalar("SELECT data FROM entities WHERE id = ?")
        .bind(meal.to_string())
        .fetch_one(&s.state.db.write)
        .await
        .unwrap();
    assert!(!raw.contains("steps"), "{raw}");

    let snap = s.snapshot(&anna).await;
    assert_eq!(
        as_meal(find(&snap, meal).unwrap()),
        &MealData {
            name: "Bread".into(),
            default_servings: 1,
            ..Default::default()
        }
    );
    // And recipe fields can be added to an old meal.
    let res = s
        .sync(
            &anna,
            0,
            vec![anna.op(meal, OpAction::SetMeal(MealField::PrepMinutes(Some(90))))],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    let snap = s.snapshot(&anna).await;
    assert_eq!(as_meal(find(&snap, meal).unwrap()).prep_minutes, Some(90));
}

fn expense(paid_by: Uuid, split_among: Vec<Uuid>, amount_minor: i64) -> ExpenseData {
    ExpenseData {
        description: "Weekly shop".into(),
        amount_minor,
        currency: "EUR".into(),
        date: "2026-11-07".into(),
        paid_by,
        split_among,
        category: Some("Groceries".into()),
        note: None,
        kind: None,
    }
}

fn create_expense(data: ExpenseData) -> OpAction {
    OpAction::Create(EntityData::Expense(data))
}

fn as_expense(e: &Entity) -> &ExpenseData {
    match &e.data {
        EntityData::Expense(x) => x,
        other => panic!("not an expense: {other:?}"),
    }
}

#[tokio::test]
async fn expenses_sync_and_merge_field_by_field() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let (a, b) = (anna.user.id, bob.user.id);

    let shop = Uuid::now_v7();
    let payback = Uuid::now_v7();
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(shop, create_expense(expense(a, vec![a, b], 4_250))),
                anna.op(
                    payback,
                    create_expense(ExpenseData {
                        description: "Settle up".into(),
                        category: None,
                        kind: Some(ExpenseKind::Settlement),
                        ..expense(b, vec![a], 2_125)
                    }),
                ),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Bob fixes the amount while Anna recategorises: both edits survive.
    s.sync(
        &bob,
        0,
        vec![bob.op(shop, OpAction::SetExpense(ExpenseField::AmountMinor(4_390)))],
    )
    .await;
    s.sync(
        &anna,
        0,
        vec![anna.op(
            shop,
            OpAction::SetExpense(ExpenseField::Category(Some("Household".into()))),
        )],
    )
    .await;

    let snap = s.snapshot(&bob).await;
    let e = as_expense(find(&snap, shop).unwrap());
    assert_eq!(e.amount_minor, 4_390);
    assert_eq!(e.category.as_deref(), Some("Household"));
    assert_eq!(e.split_among, vec![a, b]);
    assert_eq!(e.kind, None);
    let p = as_expense(find(&snap, payback).unwrap());
    assert_eq!(
        (p.kind, p.paid_by, &p.split_among),
        (Some(ExpenseKind::Settlement), b, &vec![a])
    );

    // Re-splitting to Bob alone, then deleting.
    s.sync(
        &anna,
        0,
        vec![anna.op(
            shop,
            OpAction::SetExpense(ExpenseField::SplitAmong(vec![b])),
        )],
    )
    .await;
    assert_eq!(
        as_expense(find(&s.snapshot(&bob).await, shop).unwrap()).split_among,
        vec![b]
    );
    s.sync(
        &bob,
        0,
        vec![bob.op(shop, OpAction::Delete(EntityKind::Expense))],
    )
    .await;
    assert!(find(&s.snapshot(&anna).await, shop).is_none());
}

#[tokio::test]
async fn invalid_expenses_are_rejected() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let outsider = s.create_household("carol").await;
    let (a, b, c) = (anna.user.id, bob.user.id, outsider.user.id);

    let ok = Uuid::now_v7();
    let cases: Vec<(ExpenseData, RejectCode)> = vec![
        (
            ExpenseData {
                description: " ".into(),
                ..expense(a, vec![a], 100)
            },
            RejectCode::Validation,
        ),
        (expense(a, vec![a], 0), RejectCode::Validation),
        (expense(a, vec![a], -5), RejectCode::Validation),
        (
            expense(a, vec![a], 1_000_000_000_001),
            RejectCode::Validation,
        ),
        (
            ExpenseData {
                currency: "eur".into(),
                ..expense(a, vec![a], 100)
            },
            RejectCode::Validation,
        ),
        (
            ExpenseData {
                currency: "EURO".into(),
                ..expense(a, vec![a], 100)
            },
            RejectCode::Validation,
        ),
        (
            ExpenseData {
                date: "7.11.2026".into(),
                ..expense(a, vec![a], 100)
            },
            RejectCode::Validation,
        ),
        (expense(a, vec![], 100), RejectCode::Validation),
        (expense(a, vec![a, b, a], 100), RejectCode::Validation),
        (expense(a, vec![a, c], 100), RejectCode::InvalidReference),
        (expense(c, vec![a], 100), RejectCode::InvalidReference),
        (
            ExpenseData {
                kind: Some(ExpenseKind::Settlement),
                ..expense(a, vec![a], 100)
            },
            RejectCode::Validation,
        ),
        (
            ExpenseData {
                kind: Some(ExpenseKind::Settlement),
                ..expense(a, vec![a, b], 100)
            },
            RejectCode::Validation,
        ),
    ];
    let mut ops: Vec<Op> = cases
        .iter()
        .map(|(data, _)| anna.op(Uuid::now_v7(), create_expense(data.clone())))
        .collect();
    let mut expected: Vec<RejectCode> = cases.iter().map(|(_, code)| *code).collect();

    // A valid expense, then set ops that would break it.
    ops.push(anna.op(ok, create_expense(expense(a, vec![a, b], 1_000))));
    for field in [
        ExpenseField::SplitAmong(vec![]),
        ExpenseField::PaidBy(c),
        ExpenseField::AmountMinor(0),
        ExpenseField::Currency("€".into()),
    ] {
        ops.push(anna.op(ok, OpAction::SetExpense(field)));
    }
    expected.extend([
        RejectCode::Validation,
        RejectCode::InvalidReference,
        RejectCode::Validation,
        RejectCode::Validation,
    ]);

    let res = s.sync(&anna, 0, ops).await;
    let codes: Vec<_> = res.rejected.iter().map(|r| r.code).collect();
    assert_eq!(codes, expected, "{:#?}", res.rejected);
    // The valid one landed unchanged.
    let snap = s.snapshot(&anna).await;
    let e = as_expense(find(&snap, ok).unwrap());
    assert_eq!(
        (e.amount_minor, e.paid_by, e.split_among.len()),
        (1_000, a, 2)
    );
}

fn line(
    expense_id: Uuid,
    name: &str,
    amount_minor: i64,
    split_among: Vec<Uuid>,
) -> ExpenseLineData {
    ExpenseLineData {
        expense_id,
        name: name.into(),
        amount_minor,
        split_among,
        position: 0,
    }
}

fn create_line(data: ExpenseLineData) -> OpAction {
    OpAction::Create(EntityData::ExpenseLine(data))
}

fn as_line(e: &Entity) -> &ExpenseLineData {
    match &e.data {
        EntityData::ExpenseLine(x) => x,
        other => panic!("not an expense line: {other:?}"),
    }
}

#[tokio::test]
async fn expense_lines_sync_and_merge_field_by_field() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let cleo = s.join(&anna, "cleo").await;
    let (a, b, c) = (anna.user.id, bob.user.id, cleo.user.id);

    // Anna and Bob share the shop; Cleo isn't in it, but one line is hers.
    let shop = Uuid::now_v7();
    let shampoo = Uuid::now_v7();
    let empties = Uuid::now_v7();
    let magazine = Uuid::now_v7();
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(shop, create_expense(expense(a, vec![a, b], 4_250))),
                anna.op(shampoo, create_line(line(shop, "Shampoo", 399, vec![b]))),
                anna.op(
                    empties,
                    create_line(ExpenseLineData {
                        position: 1,
                        ..line(shop, "Empties return", -325, vec![a, b])
                    }),
                ),
                anna.op(
                    magazine,
                    create_line(ExpenseLineData {
                        position: 2,
                        ..line(shop, "Magazine", 450, vec![c])
                    }),
                ),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Bob corrects the price while Anna renames it: both edits survive.
    s.sync(
        &bob,
        0,
        vec![bob.op(
            shampoo,
            OpAction::SetExpenseLine(ExpenseLineField::AmountMinor(429)),
        )],
    )
    .await;
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(
                    shampoo,
                    OpAction::SetExpenseLine(ExpenseLineField::Name("Shampoo 2×".into())),
                ),
                anna.op(
                    shampoo,
                    OpAction::SetExpenseLine(ExpenseLineField::SplitAmong(vec![b, a])),
                ),
                anna.op(
                    magazine,
                    OpAction::SetExpenseLine(ExpenseLineField::Position(0)),
                ),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    let snap = s.snapshot(&cleo).await;
    let l = as_line(find(&snap, shampoo).unwrap());
    assert_eq!(
        (
            l.expense_id,
            l.name.as_str(),
            l.amount_minor,
            &l.split_among
        ),
        (shop, "Shampoo 2×", 429, &vec![b, a])
    );
    assert_eq!(as_line(find(&snap, empties).unwrap()).amount_minor, -325);
    let m = as_line(find(&snap, magazine).unwrap());
    assert_eq!((m.position, &m.split_among), (0, &vec![c]));
}

#[tokio::test]
async fn invalid_expense_lines_are_rejected() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let outsider = s.create_household("carol").await;
    let (a, b, c) = (anna.user.id, bob.user.id, outsider.user.id);

    let shop = Uuid::now_v7();
    let payback = Uuid::now_v7();
    let pasta = Uuid::now_v7();
    let foreign = Uuid::now_v7();
    let setup = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(shop, create_expense(expense(a, vec![a, b], 2_000))),
                anna.op(
                    payback,
                    create_expense(ExpenseData {
                        kind: Some(ExpenseKind::Settlement),
                        ..expense(b, vec![a], 500)
                    }),
                ),
                anna.op(
                    pasta,
                    OpAction::Create(EntityData::Meal(MealData {
                        name: "Pasta".into(),
                        default_servings: 2,
                        ..Default::default()
                    })),
                ),
            ],
        )
        .await;
    assert!(setup.rejected.is_empty(), "{:?}", setup.rejected);
    let res = s
        .sync(
            &outsider,
            0,
            vec![outsider.op(foreign, create_expense(expense(c, vec![c], 100)))],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    let max = 1_000_000_000_000;
    let cases: Vec<(ExpenseLineData, RejectCode)> = vec![
        (line(shop, " ", 100, vec![a]), RejectCode::Validation),
        (
            line(shop, &"x".repeat(201), 100, vec![a]),
            RejectCode::Validation,
        ),
        (line(shop, "Bread", 0, vec![a]), RejectCode::Validation),
        (
            line(shop, "Bread", max + 1, vec![a]),
            RejectCode::Validation,
        ),
        (
            line(shop, "Bread", -max - 1, vec![a]),
            RejectCode::Validation,
        ),
        (line(shop, "Bread", 100, vec![]), RejectCode::Validation),
        (
            line(shop, "Bread", 100, vec![a, b, a]),
            RejectCode::Validation,
        ),
        (
            line(shop, "Bread", 100, vec![a, c]),
            RejectCode::InvalidReference,
        ),
        // The expense doesn't exist, is something else, or belongs to another household.
        (
            line(Uuid::now_v7(), "Bread", 100, vec![a]),
            RejectCode::InvalidReference,
        ),
        (
            line(pasta, "Bread", 100, vec![a]),
            RejectCode::InvalidReference,
        ),
        (
            line(foreign, "Bread", 100, vec![a]),
            RejectCode::InvalidReference,
        ),
        // Settlements have no lines.
        (line(payback, "Bread", 100, vec![a]), RejectCode::Validation),
    ];
    let mut ops: Vec<Op> = cases
        .iter()
        .map(|(data, _)| anna.op(Uuid::now_v7(), create_line(data.clone())))
        .collect();
    let mut expected: Vec<RejectCode> = cases.iter().map(|(_, code)| *code).collect();

    // Valid lines (the largest amounts, a member who isn't in the expense's split), then set ops
    // that would break one.
    let ok = Uuid::now_v7();
    for amount in [max, -max] {
        ops.push(anna.op(
            Uuid::now_v7(),
            create_line(line(shop, "Edge", amount, vec![b])),
        ));
    }
    ops.push(anna.op(ok, create_line(line(shop, "Bread", 250, vec![b]))));
    for field in [
        ExpenseLineField::Name("".into()),
        ExpenseLineField::AmountMinor(0),
        ExpenseLineField::SplitAmong(vec![]),
        ExpenseLineField::SplitAmong(vec![b, c]),
    ] {
        ops.push(anna.op(ok, OpAction::SetExpenseLine(field)));
    }
    expected.extend([
        RejectCode::Validation,
        RejectCode::Validation,
        RejectCode::Validation,
        RejectCode::InvalidReference,
    ]);
    // A line can't become something else.
    ops.push(anna.op(ok, OpAction::SetExpense(ExpenseField::AmountMinor(250))));
    expected.push(RejectCode::KindMismatch);

    let res = s.sync(&anna, 0, ops).await;
    let codes: Vec<_> = res.rejected.iter().map(|r| r.code).collect();
    assert_eq!(codes, expected, "{:#?}", res.rejected);
    // The valid ones landed unchanged.
    let snap = s.snapshot(&anna).await;
    let l = as_line(find(&snap, ok).unwrap());
    assert_eq!(
        (l.name.as_str(), l.amount_minor, &l.split_among),
        ("Bread", 250, &vec![b])
    );
    let lines = snap
        .iter()
        .filter(|e| e.data.kind() == EntityKind::ExpenseLine)
        .count();
    assert_eq!(lines, 3);
}

/// Clients delete an expense together with its lines (and undo writes them all back), like a
/// meal with its ingredients. A line written to an already deleted expense, e.g. from a device
/// that was offline, is still accepted, so outboxes drain; clients ignore lines whose expense
/// isn't there.
#[tokio::test]
async fn deleting_an_expense_hides_its_lines() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let bob = s.join(&anna, "bob").await;
    let (a, b) = (anna.user.id, bob.user.id);

    let shop = Uuid::now_v7();
    let wine = Uuid::now_v7();
    let deposit = Uuid::now_v7();
    let shop_data = expense(a, vec![a, b], 3_000);
    let wine_data = line(shop, "Wine", 899, vec![a]);
    let deposit_data = ExpenseLineData {
        position: 1,
        ..line(shop, "Deposit", -25, vec![a, b])
    };
    s.sync(
        &anna,
        0,
        vec![
            anna.op(shop, create_expense(shop_data.clone())),
            anna.op(wine, create_line(wine_data.clone())),
            anna.op(deposit, create_line(deposit_data.clone())),
        ],
    )
    .await;
    let cursor = s.sync(&bob, 0, vec![]).await.cursor;

    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(wine, OpAction::Delete(EntityKind::ExpenseLine)),
                anna.op(deposit, OpAction::Delete(EntityKind::ExpenseLine)),
                anna.op(shop, OpAction::Delete(EntityKind::Expense)),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);

    // Other devices get the tombstones; a full sync has none of them.
    let res = s.sync(&bob, cursor, vec![]).await;
    for id in [shop, wine, deposit] {
        assert!(find(&res.changes, id).unwrap().deleted);
    }
    let cursor = res.cursor;
    let snap = s.snapshot(&bob).await;
    for id in [shop, wine, deposit] {
        assert!(find(&snap, id).is_none());
    }

    // Bob was offline and added a line meanwhile: accepted, but its expense is gone.
    let late = Uuid::now_v7();
    let res = s
        .sync(
            &bob,
            cursor,
            vec![bob.op(late, create_line(line(shop, "Crisps", 199, vec![b])))],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    let snap = s.snapshot(&anna).await;
    assert!(find(&snap, shop).is_none());
    assert_eq!(as_line(find(&snap, late).unwrap()).expense_id, shop);

    // Undo: the expense first, then its lines, with newer clocks.
    let res = s
        .sync(
            &anna,
            0,
            vec![
                anna.op(shop, create_expense(shop_data)),
                anna.op(deposit, create_line(deposit_data)),
                anna.op(wine, create_line(wine_data)),
            ],
        )
        .await;
    assert!(res.rejected.is_empty(), "{:?}", res.rejected);
    let snap = s.snapshot(&bob).await;
    assert_eq!(as_expense(find(&snap, shop).unwrap()).amount_minor, 3_000);
    assert_eq!(as_line(find(&snap, deposit).unwrap()).amount_minor, -25);
    assert_eq!(as_line(find(&snap, wine).unwrap()).split_among, vec![a]);
}
