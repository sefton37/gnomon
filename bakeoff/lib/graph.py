"""A small typed property graph with time-stamped, supersedable relations.

Days are integers (simulated days since the start of a life). A relation is valid
from `valid_from` (inclusive) until `valid_to` (exclusive, None while open).
"""


class Graph:
    def __init__(self):
        self.entities = {}
        self.relations = {}
        self._n = 0

    def add_entity(self, eid, etype, name, **attrs):
        self.entities[eid] = {"id": eid, "type": etype, "name": name, "attrs": attrs}
        return eid

    def add_relation(self, rtype, src, dst, day):
        self._n += 1
        rid = "r%d" % self._n
        self.relations[rid] = {"id": rid, "type": rtype, "src": src, "dst": dst, "valid_from": day,
                               "valid_to": None, "superseded_by": None}
        return rid

    def supersede(self, rid, new_dst, day):
        """Close relation `rid` at `day` and open a same-typed relation to `new_dst`."""
        old = self.relations[rid]
        new = self.add_relation(old["type"], old["src"], new_dst, day)
        old["valid_to"] = day
        old["superseded_by"] = new
        return new

    def current(self, src, rtype, day=None):
        out = []
        for r in self.relations.values():
            if r["src"] != src or r["type"] != rtype:
                continue
            if day is None:
                if r["valid_to"] is None:
                    out.append(r)
            elif r["valid_from"] <= day and (r["valid_to"] is None or day < r["valid_to"]):
                out.append(r)
        return out

    def hop(self, src, path, day=None):
        """Follow `path` (relation types) from `src`; entities reached by currently valid edges."""
        frontier = [src]
        for rtype in path:
            nxt = []
            for e in frontier:
                nxt.extend(r["dst"] for r in self.current(e, rtype, day))
            frontier = nxt
        return frontier

    def name(self, eid):
        return self.entities[eid]["name"]

    def to_dict(self):
        return {"entities": list(self.entities.values()), "relations": list(self.relations.values())}

    @classmethod
    def from_dict(cls, d):
        g = cls()
        for e in d["entities"]:
            g.entities[e["id"]] = dict(e)
        for r in d["relations"]:
            g.relations[r["id"]] = dict(r)
        g._n = len(g.relations)
        return g
