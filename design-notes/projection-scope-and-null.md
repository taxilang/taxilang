---
title: Projection scope, null, and values that can't be found
description: What a projected item can see, what null means, and what a field returns when there's nowhere left to look.
status: proposed
updated: 2026-11-30
tags: [taxiql, projections, scope, nulls]
---

A field in a projection is usually resolved by type. The reference gives the order: the object being
projected, then other data in the query, then service calls. It doesn't say what "other data" includes,
what a null on the object means, or what the field gets when all three come up empty. ORBI-100 and
ORBI-106 are both wrong answers that came from those gaps.

Three rules are settled. Four decisions are open, and each has a proposal below.

> [!NOTE]
> The settled rules are implemented on the branch `spike/sibling-scope` in the Orbital repository, not
> merged. Nothing proposed in the open decisions is built. Where a behaviour is stated as "today", it
> was either run in a test during ORBI-100 or is quoted from a ticket; the text says which.

| Item | Question | Status |
|---|---|---|
| [R-01](#r-01) | Can an item see its siblings? | :status[designed] |
| [R-02](#r-02) | Is a null on the item an answer? | :status[designed] |
| [R-03](#r-03) | Do lambdas follow the same scope rule? | :status[designed] |
| [D-01](#d-01) | What does a list return when there's nowhere left to look? | :status[proposed] |
| [D-02](#d-02) | What does a model return when it can't be built? | :status[proposed] |
| [D-03](#d-03) | Does the sibling rule cover references by name? | :status[proposed] |
| [D-04](#d-04) | When the item and an ancestor both hold a list of the type, which wins? | :status[proposed] |

The examples share one schema:

```taxi
model Product {
   id : ProductId inherits String
   categories : Category[]
   reviews : Review[]
}
model Review {
   id : ReviewId inherits String
   reviewer : ReviewerName?
   tags : ReviewTag[]?
}
type Category inherits String
type ReviewerName inherits String
type ReviewTag inherits String
```

## Settled rules

### R-01 · Siblings are never in scope

:status[designed]

While a collection is being iterated, each item sees itself and its ancestors' other fields. It does
not see the collection it came from, so it can't see its siblings.

```taxi
find { Product[] } as {
   reviews : Review[] as {
      id : ReviewId
      tags : ReviewTag[]?        // this review's tags only
      categories : Category[]    // from the parent Product: still visible
   }[]
}[]
```

Before this rule, a review with `tags: null` returned its siblings' tags. That was run in a test on
the ORBI-100 fix branch: with one sibling holding `["fast","cheap"]`, the review got
`[[fast, cheap], null]`.

### R-02 · A null on the item is an answer

:status[designed]

If the item declares the field and its value is null, the field is null. The engine doesn't look in
outer scope and doesn't call a service. `@FirstNotEmpty` on the projected field opts in to looking
further: it treats null, empty and blank as "not found".

:::compare
```taxi title="Null is kept"
reviews : Review[] as {
   reviewer : ReviewerName?
}[]
// reviewer is null on the item -> null
```

```taxi title="Opt in to keep looking"
reviews : Review[] as {
   @FirstNotEmpty
   reviewer : ReviewerName?
}[]
// null on the item -> outer scope -> services
```
:::

A field the item doesn't declare at all is a different case. It has no answer on the item, so the
search continues to outer scope and services as before.

### R-03 · Lambdas follow the same scope rule

:status[designed]

`Review[].map((Review) -> …)` iterates, so R-01 and R-02 apply inside the lambda exactly as they do
inside a nested projection. This is being implemented on the spike branch, along with a check of the
other iterating functions.

## Open decisions

### D-01 · A list with nowhere left to look

:status[proposed]

A projection asks for a list by type. The item doesn't have one, nothing in scope has one, and no
service can supply one. What is the field's value?

```taxi
find { Product[] } as {
   id : ProductId
   sanctions : Sanction[]      // nothing can supply Sanction[]
   warnings : Warning[]?       // nothing can supply Warning[]
}[]
```

**Today.** ORB-236 (2024) specified: a non-nullable list becomes `[]`, a nullable list becomes null.
ORB-1218 records that the engine doesn't hold to this. Two overloads of the same rule disagree for a
nullable list, so `Warning[]?` is null on some paths and `[]` on others. The spike hit the `[]` path:
a nullable list with `@FirstNotEmpty` and nothing left to find returned `[]`, not null.

Scalars follow a different rule: a non-nullable scalar that can't be found fails the query, and a
nullable one is null. That is the engine's stated policy; ORB-1218 suspects it also varies by path
and asks for tests before anything is changed.

**Options.**

| | `Sanction[]` (non-nullable) | `Warning[]?` (nullable) |
|---|---|---|
| A · Keep ORB-236, fix the inconsistency | `[]` | null |
| B · Lists are not special (ORB-1218) | query fails | null |
| C · Always empty | `[]` | `[]` |

With B, an empty list is asked for explicitly, using the coalesce operator that already exists:

```taxi
sanctions : Sanction[] = Sanction[]? ?: []
```

ORB-1218 notes this form reads a type while populating a field of the same type, and that the risk of
recursion needs a test before it's relied on.

**Considerations.**

- *Unsurprising.* `[]` reads as "this product has no sanctions". Returning it when the engine couldn't
  find out is a false answer that looks like a true one. For an entitlement or screening report, that
  is the worst kind. On this measure B is the unsurprising option and C the most surprising.
- *Value of the offering.* ORB-236 exists because failing a whole query over one list that couldn't be
  enriched felt hostile: the pitch is "state the contract, get the data". B brings that back for every
  non-nullable list. The cost is one `?` per field, and the query author then sees null, which is
  honest. B doesn't remove capability, but it does make the default stricter.
- *Consistency.* B gives one rule for scalars, lists and models: non-nullable fails, nullable is null.
  A keeps lists as a special case that every other rule has to carve around, including R-02 and D-02.
- *Breaking change.* B changes results for every existing query with a non-nullable list that can't
  be resolved. Those queries succeed today and would fail.

**Recommendation.** B, in two steps.

1. Now: a nullable list with nowhere left to look is always null. This is what ORB-236 already
   specified, so it's a bug fix under every option, and it closes one of the spike's two failing cases.
2. With ORB-1218: a non-nullable list that can't be found fails the query, shipped as a breaking
   change with the `?: []` idiom documented and tested first. ORB-1218 asks for a test matrix of what
   each path does today before anything changes; that still applies.

> [!IMPORTANT]
> One case sits between this decision and R-02: the item declares the list, its value is null, and the
> projection declares the field non-nullable (`tags : ReviewTag[]`). R-02 says null is the answer, but
> the field can't hold null. The proposal is to treat it like any other non-nullable field under the
> chosen option: `[]` under A, a failed query under B. What the engine does today in this case was not
> tested.

### D-02 · A model that can't be built

:status[proposed]

A projection asks for a model by type. The engine would build it from a lookup, but the lookup key is
null, or the lookup returns nothing, or some of the model's required fields can't be found.

```taxi
model Order {
   id : OrderId inherits String
   promoCode : PromoCode? inherits String
}
model Promotion {
   label : PromotionLabel inherits String
   discount : DiscountRate inherits Decimal
}
service PromotionService {
   operation getPromotion(PromoCode) : Promotion
}
```

Order `o2` has `promoCode: null`.

:::compare
```taxi title="A · rows at the root"
find { Order[] } as {
   id : OrderId
   promotion : Promotion?
}[]
```

```taxi title="B · rows in a named field"
find {
   orders : Order[] as {
      id : OrderId
      promotion : Promotion?
   }[]
}
```
:::

**Today** (from ORBI-106 and the reproducer in vyne !2317).

| Shape | Result for `o2` |
|---|---|
| A, in a unit test | `promotion: { label: null, discount: null }` |
| A, on a running Orbital | `promotion: null` (reported in !2317 for the same shape) |
| B | the whole query fails: `No data sources were found that can return PromotionLabel` |

The `?` on `promotion` changes nothing in either shape.

**Options.**

| | `Promotion?` | `Promotion` (non-nullable) |
|---|---|---|
| A · Null, all or nothing | null | follows [D-01](#d-01): fails under its option B |
| B · Empty shell | `{ label: null, discount: null }` | the same shell |
| C · Strict | query fails | query fails |

**Considerations.**

- *Unsurprising.* `Promotion?` says "there may be no promotion", so null is what a reader expects. A
  shell with every required field null is a `Promotion` that breaks its own declaration, and a
  consumer can't tell it from a real promotion with missing data. Failing the query over one order
  with no promo code is the most surprising of the three.
- *Value of the offering.* Mixed data is the normal case: some orders have a promotion, most don't.
  A query that fails on the first row without one makes named fields unusable for real data, and a
  named field is the only way to fetch two unrelated things in one query. Option A costs nothing here.
  Option C does.
- *Consistency.* A is the same rule as scalars and as [D-01](#d-01) option B: nullable is null,
  non-nullable fails. It also makes the two query shapes agree, which is ORBI-106's actual complaint.
- *Partial builds.* If `label` can be found and `discount` can't, the model has a required field
  missing. Under A the whole `Promotion?` is null, not a half-filled object. Fields the model itself
  declares optional (`discount : DiscountRate?`) can be null inside a built model.
- *A null key.* When the only input to a lookup is null, the engine has no input, so it shouldn't
  call the service. That is "nowhere left to look", and the result follows the table above.
- *R-02 overlap.* If the item itself declares `promotion : Promotion?` and the value is null, R-02
  already makes it null with no lookup. `@FirstNotEmpty` then means "try to build one", and if that
  fails, the result again follows the table. Neither was tested on the spike.

**Recommendation.** A. A nullable model that can't be built is null, in every query shape, and a
model is built whole or not at all. Fix ORBI-106 to this now, since it only affects `Model?`. The
non-nullable case changes results that succeed today, so it moves with [D-01](#d-01) step 2.

### D-03 · References by name

:status[proposed]

R-01 hides siblings from resolution by type. Does it also apply when the query names the collection?

:::compare
```taxi title="By type · covered by R-01"
find { Product[] } as {
   reviews : Review[] as {
      id : ReviewId
      tags : ReviewTag[]?
   }[]
}[]
```

```taxi title="By name · this decision"
find { Product[] } as (p : Product) -> {
   reviews : Review[] as {
      id : ReviewId
      allForProduct : Review[] = p.reviews
   }[]
}[]
```
:::

**Today.** Not pinned by a test. A reference by name on the item itself works and bypasses the fact
search: `tags : ReviewTag[] = r.tags` was ORBI-100's workaround. Whether `p.reviews` from inside the
nested item returns the full list on the spike branch has not been run. The spike excludes values by
identity, so it needs a test to show it leaves named references alone.

**Options.**

| | `allForProduct : Review[] = p.reviews` |
|---|---|
| A · The rule covers implicit resolution only | the product's full review list |
| B · The rule covers everything reachable | null, or the item alone |

**Considerations.**

- *Unsurprising.* `p.reviews` names a field. Returning anything other than that field's value would
  be a second surprise added to fix the first. R-01 exists because by-type resolution found data the
  author never asked for; a reference by name is the author asking.
- *Value of the offering.* Sibling data is sometimes what the query needs: a rank within the group, a
  share of a total, "other reviews for this product". Option B removes the only way to write those.
  Option A keeps them, and makes the query say so in its text.
- *Consistency.* The reference already separates the two idioms: by type is discovery, by name is
  field access. R-02 fits the same line, since a named read of a null field is null. A keeps "explicit
  wins over implicit" as one rule across scope, null handling and lambdas.

**Recommendation.** A. R-01 governs resolution by type. A reference by name always returns the value
it names, including an ancestor's collection that holds the current item. Pin it with tests on the
spike branch for nested projections and for lambdas.

**One related case to settle with it.** Inside an item, a field can ask by type for the very
collection being iterated:

```taxi
reviews : Review[] as {
   id : ReviewId
   others : Review[]      // by type, not by name
}[]
```

Under R-01 the list isn't in scope, so the normal order applies and the engine may call
`getReviews(ProductId)` again, once per item. Three choices: let the normal order run, return
nothing without a lookup, or reject it at compile time. The proposal is to let the normal order run,
because it's the same rule as everywhere else, and to add a compiler warning that points to the
by-name form. What the spike does here has not been run.

### D-04 · The item's list and an ancestor's list

:status[proposed]

The item has a list of the requested type, and so does an ancestor. This is not about siblings:
R-01 has already removed those.

```taxi
model Product {
   id : ProductId inherits String
   featuredTags : ReviewTag[]
   reviews : Review[]
}

find { Product[] } as {
   reviews : Review[] as {
      id : ReviewId
      tags : ReviewTag[]
   }[]
}[]
```

Review `r1` has `tags: ["fast"]`. Its product has `featuredTags: ["outer"]`.

**Today.** Run in tests on the spike branch.

| Build | `r1.tags` |
|---|---|
| ORBI-100 fix (!2508), with its item-first mode | `["fast"]` |
| Spike after that mode was removed | `["fast", "outer"]` |
| Same shape with a scalar (`reviewer`), any build | the item's own value |

Removing the mode as a workaround exposed this: it was doing two jobs. One was hiding siblings, which
R-01 now does properly. The other was this case, which R-01 doesn't touch. The test expecting
`["fast"]` is on the spike branch, disabled.

**Options.**

| | `r1.tags` |
|---|---|
| A · Item first | `["fast"]`. The ancestor's list is used only when the item has none |
| B · Join | `["fast", "outer"]` |

**Considerations.**

- *Unsurprising.* The reference gives an order: the object in scope, then other data, then services.
  An order means the first source that answers wins. Nobody reading `tags : ReviewTag[]` on a review
  expects the product's featured tags mixed in.
- *Value of the offering.* Gathering every value of a type across scopes is useful, and there is
  already an explicit function for it, `collectAllInstances`. Under A, that stays the way to ask for
  everything, and the default stays narrow.
- *Consistency.* Scalars are already item first. B makes lists the one kind of field that merges
  scopes, which is the same special-casing [D-01](#d-01) recommends removing. A also matches R-02:
  what the item says is the answer.

**Recommendation.** A. Resolution by type stops at the first scope that answers, for lists as for
scalars. Implement it as that general rule, not as a mode on one class, and re-enable the disabled
test.

**One related case.** `collectAllInstances(T)` inside a nested item currently gathers the item's
values and the ancestor's. That fits the function's purpose, so the proposal is to leave it, with
siblings still excluded under R-01. The spike found its result is malformed in this position (the
item's list appears beside its own members); that is a defect, not a decision.

## What follows from the recommendations

| Step | Depends on | Changes existing results |
|---|---|---|
| Nullable list with nowhere to look is null | [D-01](#d-01) step 1 | Only where the engine returned `[]` for a nullable list |
| `Model?` that can't be built is null in every shape | [D-02](#d-02) | Shape B stops failing; shape A returns null, not a shell |
| Named references pinned by tests | [D-03](#d-03) | No |
| Lists resolve item first, like scalars | [D-04](#d-04) | Only where an item's list was joined with an ancestor's |
| Non-nullable lists and models fail when not found | [D-01](#d-01) step 2, ORB-1218 | Yes, breaking |

Not covered here:

- A list type that is present but null on the source is never looked up through a service, even with
  `@FirstNotEmpty` and even at the top level. The spike found this and didn't find the cause. It's a
  defect against R-02's opt-in, not a decision.
- Inside `filter`, `first`, `any`, `sum`, `fold` and the other iterating functions, a member can't see
  its ancestors by type at all, and a `map` lambda never discovers a field through a service. Both
  were already true before this work. They don't leak siblings, but they don't match R-01's "an item
  sees its ancestors" either, and need their own work.
- Performance of the sibling exclusion. It will be measured once these decisions are settled.
