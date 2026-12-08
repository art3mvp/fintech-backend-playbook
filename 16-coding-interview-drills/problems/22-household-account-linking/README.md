# 22 · Link accounts into households (union-find)

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Union-find (disjoint set union) | 20-25 min |

## Problem

For KYC and concentration limits, Acme needs to know which accounts belong to the same client. Each account has
identifiers such as `email:...`, `iban:...`, `phone:...`. Two accounts belong to the same household if they share
any identifier, **directly or through a chain** of other accounts. Identifiers are compared case-insensitively
and ignoring spaces. Return the households: each sorted by account id, the list sorted by its first account id.

```java
List<List<String>> households(List<Account> accounts)   // record Account(String accountId, List<String> identifiers)
```

## Examples

```
ACC1: email:ana@example.com, iban:ES11 0001
ACC2: iban:ES110001, phone:+34600000001        (same IBAN as ACC1, written without the space)
ACC3: email:bob@example.org
ACC4: phone:+34600000001                        (same phone as ACC2 -> linked to ACC1 through ACC2)
ACC5: EMAIL:Bob@Example.org, iban:NL22          (same email as ACC3, different case)
ACC6: iban:DE33
```

Result: `[[ACC1, ACC2, ACC4], [ACC3, ACC5], [ACC6]]`.

Chain: `A1{x}, A2{y}, A3{x, y}` → one household `[A1, A2, A3]` - A1 and A2 share nothing directly.

## Constraints

- Up to 10^5 accounts and 10^6 identifiers.

## Hints

<details><summary>Hint 1</summary>
This is "connected components". BFS over an account graph works but building all pairwise edges can be O(n²)
for a popular identifier.
</details>

<details><summary>Hint 2</summary>
Remember the first account that used each identifier; every later account with that identifier is unioned with it.
That creates at most one union per identifier occurrence.
</details>

## Approach

Union-find over account indices with **path halving** in `find` and **union by size**. A
`Map<String, Integer> firstOwner` from normalised identifier to the first account index that used it;
`putIfAbsent` returns the existing owner, and we union with it. Finally group indices by `find(i)` with
`groupingBy` and sort.

## Complexity

- O(I · α(n)) for I identifier occurrences, where α is the inverse Ackermann function (≤ 4 in practice), plus
  O(n log n) for sorting the output. O(n + I) space.

## Edge cases to say out loud

- Normalisation decides correctness: emails case-insensitive, IBANs without spaces, phones in E.164.
- An identifier shared by thousands of accounts (a shared corporate phone) would merge unrelated clients:
  blacklist such identifiers or cap the group size and flag for manual review.

## Follow-up questions

- **New accounts arrive continuously?** Union-find is naturally incremental: `union` on every new account; persist
  the parent array (or a `householdId` column) and the identifier index.
- **An account is deleted or an identifier changes?** Union-find cannot split. Recompute the affected component
  offline (BFS on the identifier graph) - a classic trade-off of the structure.
- **At scale?** Graph connected components in a batch job (Spark GraphFrames) or a graph database.
- **BFS alternative?** Build a bipartite graph account ↔ identifier and BFS from each unvisited account: O(n + I),
  also fine; union-find is shorter to write.

## Expected output of `main`

```text
Example 1: households=3 [[ACC1, ACC2, ACC4], [ACC3, ACC5], [ACC6]]
Example 2: households=1 [[A1, A2, A3]]
```
