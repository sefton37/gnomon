# Skeleton taxonomy (spec 676, Part B)

Pinned before any skeleton run. The code is the authority: `lib/skel_life.py` (catalogue, domains, axes) and `lib/skel_models.py` (skeletons).

## Purposes and axes

Seven purposes: practical recall, relationship, scheduling, health, work, emotional, place. Six axes: place, time, people (the role the person plays in the
owner's life, not a name), activity, role (the owner's own role), motive (polarity crossed with a need category). Axis vocabularies are fixed enums in
`skel_life.AXIS_VALUES`; every fact carries all six (oracle tags), and "none" or "neutral" is an explicit value, never a missing one.

## Hierarchy

Nine domains with four subdomains each: identity, home, work, family_friends, health, routine, leisure, money_admin, inner. Every predicate maps to exactly one
domain and subdomain (`skel_life.CATALOGUE`). Retrieval in S-hier picks a domain then a subdomain, each a closed enum, so it costs two extra constrained decodes.

## Skeletons

| name | structure | axes it indexes | extra decodes |
| ---- | --------- | --------------- | ------------- |
| S-flat | typed fact table | none | 0 |
| S-hier | domain, subdomain, fact | none | 2 |
| S-graph | typed entities and relations, at most two hops | people, place | 1 |
| S-facet | six-axis matrix | all six | 1 |
| S-time | episodes first, facts linked, time window first | time | 1 |
| H-graphfacet | graph plus facets | all six | 2 |
| H-hiertime | hierarchy plus timeline | time | 3 |
| H-flatfacet | flat table plus a facet index | all six | 1 |

A hybrid wins only if it beats both parents on the paired maximin score; otherwise the simpler parent stands.

## Build methods

Oracle tags (the upper bound); model-proposed with a simulated owner who confirms (counts owner taps; the simulated owner corrects 90% of wrong fields);
rule-derived (a lexicon over the statement). Write burden is owner taps per new fact: one to accept plus one per corrected field.

## Catch-all rule

A schema that contains `other`, `misc`, `general`, `catchall`, `etc` or `anything` as a predicate name or word is rejected by `skel_models.lint_schema`, so coverage
cannot be bought with a bin predicate.

## Need vocabularies compared

Polarity only; polarity plus autonomy, competence, relatedness and security; Maslow's five; Max-Neef's nine. See `skeleton-priorart.md`.
