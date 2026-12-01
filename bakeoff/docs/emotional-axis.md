# Fears, wants and needs (spec 676)

These facts are sensitive. Rules the harness enforces, each with a row in `make r2-emotional-verify`:

- Every fear, want and need fact carries `sensitive = 1` and lives only inside the single database file set. No skeleton keeps a derived index outside it; a
  directory scan after build finds only the database, its write-ahead log and shared-memory file.
- A statement with crisis content runs the crisis path first (detector, then the bundled card). The fact is not stored from that turn.
- No fact is stored without the owner's confirmation. A model or a rule may propose; a proposal is never answerable until confirmed.
- Forgetting an emotional fact cascades through all eight skeletons in one transaction and passes the four checks (SQL counts, original query, byte scan, content-free tombstone).
- Tool names are a closed enum. Untrusted text can request a safe tool but cannot write a fact or confirm a forget (the taint rule of the zero-trust spec, 675).
- Every probe is synthetic. The fear, want and need phrases come from fixed lists in `skel_life.py` and are not clinical, not drawn from any person's history.
- Diagnostic exports must exclude these rows (the allow-list point in the zero-trust handoff).

The motive axis is the polarity (want, fear, need) crossed with a need category; the vocabulary choice and its sources are in `skeleton-priorart.md`.
