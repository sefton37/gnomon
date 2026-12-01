# Skeleton prior art (spec 676, Part B)

Status key. **P**: page fetched on 2026-11-30 and read for the stated property. **V**: title, first author, year and DOI confirmed against the Crossref
record on 2026-11-30; the paper's conclusions were NOT read, so the "used for" column states only what the title and the literature's general
account support. **U**: UNFETCHED, from general knowledge, recalled locator, to be verified before anything rests on it.

| id | source | status | locator | used for |
| -- | ------ | ------ | ------- | -------- |
| P1 | schema.org Person (the type page) | P | https://schema.org/Person | S-flat typed properties; people (knows, spouse, children, sibling, colleague), place (homeLocation, workLocation), role (jobTitle, hasOccupation); H-flatfacet |
| V1 | Balog and Kenter 2019, Personal Knowledge Graphs: A Research Agenda | V | doi 10.1145/3341981.3344241 | S-graph typed entities and relations; H-graphfacet; people |
| V2 | Skjaeveland et al. 2023, An Ecosystem for Personal Knowledge Graphs: A Survey and Research Roadmap (SSRN preprint) | V | doi 10.2139/ssrn.4432100 | S-graph; H-graphfacet |
| V3 | Conway and Pleydell-Pearce 2000, The construction of autobiographical memories in the self-memory system | V | doi 10.1037/0033-295x.107.2.261 | S-hier lifetime periods and general events; S-time episodes; H-hiertime; time, role |
| V4 | Bergman et al. 2010, The effect of folder structure on personal file navigation | V | doi 10.1002/asi.21415 | S-hier folder depth; H-hiertime |
| V5 | Elsweiler and Ruthven 2007, Towards memory supporting personal information management tools | V | doi 10.1002/asi.20570 | S-facet recall cues; people, place, time, activity |
| V6 | Blanc-Brude and Scapin 2007, What do people recall about their documents? | V | doi 10.1145/1216295.1216319 | S-facet; place, time, activity |
| V7 | Dumais et al. 2003, Stuff I've seen | V | doi 10.1145/860435.860451 | S-time; S-facet; time, people |
| V8 | Yee et al. 2003, Faceted metadata for image search and browsing | V | doi 10.1145/642611.642681 | S-facet; H-flatfacet; H-graphfacet; place, time, people, activity |
| V9 | van Hage et al. 2009, Combining ship trajectories and semantics with the simple event model (SEM) | V | doi 10.1145/1631024.1631039 | S-time events as first-class records; the Crossref title shows this DOI is an application of SEM, not its definition paper |
| V10 | Gurrin, Smeaton and Doherty 2014, LifeLogging: Personal Big Data | V | doi 10.1561/1500000033 | S-time lifelog timelines; place, time, activity |
| V11 | Deci and Ryan 2000, The "What" and "Why" of Goal Pursuits: Human Needs and the Self-Determination of Behavior | V | doi 10.1207/s15327965pli1104_01 | motive: self-determination theory, three needs |
| V12 | Chen et al. 2015, Basic psychological need satisfaction, need frustration, and need strength across four cultures | V | doi 10.1007/s11031-014-9450-1 | motive: cross-cultural support (Crossref lists online 2014, print volume 2015) |
| V13 | Tay and Diener 2011, Needs and subjective well-being around the world | V | doi 10.1037/a0023779 | motive: needs found across nations, not in Maslow's order |
| V14 | Markus and Nurius 1986, Possible selves | V | doi 10.1037/0003-066x.41.9.954 | motive: want and fear poles |
| U1 | van Hage et al. 2011, Design and use of the Simple Event Model (SEM), Journal of Web Semantics 9(2) | U | recalled: J. Web Semantics 9(2) | S-time (the SEM definition; not fetched) |
| U2 | Tulving 1972, Episodic and semantic memory, in Organization of Memory (Academic Press), pp. 381-403 | U | recalled: book chapter | S-time; H-hiertime; time |
| U3 | Barsalou 1988, The content and organization of autobiographical memories, in Remembering Reconsidered (Cambridge University Press) | U | recalled: book chapter | S-hier general events; place, people |
| U4 | Ranganathan 1933, Colon Classification (PMEST facets: personality, matter, energy, space, time) | U | recalled: book | S-facet; place, time, activity |
| U5 | Maslow 1943, A theory of human motivation, Psychological Review 50(4) | U | recalled: doi 10.1037/h0054346 | motive: only the lower-tier safety category is used (security) |
| U6 | Max-Neef 1991, Human Scale Development (Apex Press): nine needs by four existential categories | U | recalled: book | motive: the richest vocabulary, a comparison arm |
| U7 | Barreau and Nardi 1995, Finding and reminding: file organization from the desktop, SIGCHI Bulletin 27(3) | U | recalled: SIGCHI Bulletin 27(3) 39-43 | S-hier; S-time |
| U8 | Allen 1983, Maintaining knowledge about temporal intervals, Communications of the ACM 26(11) | U | recalled: doi 10.1145/182.358434 | S-time window predicates |
| U9 | FOAF vocabulary specification | U | recalled: the FOAF spec page | S-graph people relations |

PIMO (the personal information model ontology) was named in the plan but no confirmed record was found, so it is not cited.

## Where schema.org Person has no property

The Person type page (fetched 2026-11-30, 288 linked property names, `knows`, `homeLocation` and `seeks` present as positive controls) has no health, schedule,
fear, want or need property: `healthCondition`, `schedule`, `fear`, `fears`, `want`, `wants`, `need`, `needs` and `medicalCondition` are all absent. Those
purposes (health, scheduling, emotional) therefore have no standard vocabulary to adopt, which is why the catalogue defines its own predicates for them.

## Needs model

The motive axis crosses polarity (want, fear, need) with a need category. Self-determination theory (V11) is the primary model: it has the strongest cross-cultural
testing of the options (V12 across four cultures, V13 across nations) and its three needs (autonomy, competence, relatedness) are a three-value enum a small model
can tag. Security is added as a fourth value because the theory does not cover physical or financial safety. Maslow's ordering (U5) is not used, only his lower-tier
safety category: V13 found the needs universal across nations but not in his order. Possible selves (V14) supply the want and fear poles. Max-Neef's nine needs by four
existential categories (U6) is the richest and least tested option, so it is a comparison arm, not the default. Four vocabularies are compared on model tagging
accuracy against the oracle, on the share of statements with more than one defensible tag, and on end-to-end id selection: polarity only; polarity plus the three
needs plus security; Maslow's five; Max-Neef's nine.
