"""Small statistics helpers: bootstrap intervals, Cohen's kappa, Spearman agreement."""
import random


def bootstrap_ci(values, n=2000, seed=1, alpha=0.05):
    """(lo, hi, mean) with a percentile bootstrap over items."""
    vals = list(values)
    if not vals:
        return (0.0, 0.0, 0.0)
    rng = random.Random(seed)
    k = len(vals)
    means = sorted(sum(vals[rng.randrange(k)] for _ in range(k)) / k for _ in range(n))
    lo = means[int(alpha / 2 * n)]
    hi = means[min(n - 1, int((1 - alpha / 2) * n))]
    return (lo, hi, sum(vals) / k)


def kappa(a, b):
    """Cohen's kappa for two equal-length label lists."""
    if len(a) != len(b) or not a:
        raise ValueError("need two equal, non-empty label lists")
    n = len(a)
    po = sum(1 for x, y in zip(a, b) if x == y) / n
    cats = set(a) | set(b)
    pe = sum((a.count(c) / n) * (b.count(c) / n) for c in cats)
    return 1.0 if pe == 1 else (po - pe) / (1 - pe)


def spearman(rank_a, rank_b):
    """Spearman correlation of two orderings (lists of ids, best first) over their common ids."""
    common = [x for x in rank_a if x in set(rank_b)]
    n = len(common)
    if n < 2:
        return 0.0
    pa = {x: i for i, x in enumerate(x for x in rank_a if x in set(common))}
    pb = {x: i for i, x in enumerate(x for x in rank_b if x in set(common))}
    d2 = sum((pa[x] - pb[x]) ** 2 for x in common)
    return 1 - 6 * d2 / (n * (n * n - 1))


def wilson(successes, n, z=1.96):
    if n == 0:
        return (0.0, 0.0)
    p = successes / n
    d = 1 + z * z / n
    c = p + z * z / (2 * n)
    m = z * ((p * (1 - p) / n + z * z / (4 * n * n)) ** 0.5)
    return ((c - m) / d, (c + m) / d)
