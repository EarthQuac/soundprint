"""Keep shipped CLAP assets stable across small CPU text-encoder rounding differences."""
import json

# Compare with the last published values, never a series of incremental deltas.
ABS_TOLERANCE = 5e-7


def retain_vectors(old, new):
    if isinstance(new, dict):
        previous = old if isinstance(old, dict) else {}
        return {k: retain_vectors(previous.get(k), v) for k, v in new.items()}
    if isinstance(new, list):
        if not isinstance(old, list) or len(old) != len(new):
            return new
        if all(type(v) in (int, float) for v in new):
            if all(type(a) in (int, float) and abs(a - b) <= ABS_TOLERANCE
                   for a, b in zip(old, new)):
                return old
            return new
        return [retain_vectors(a, b) for a, b in zip(old, new)]
    return new


def write_asset(path, generated):
    old = json.loads(path.read_text(encoding="utf-8")) if path.exists() else None
    selected = retain_vectors(old, generated)
    data = json.dumps(selected, indent=2, allow_nan=False) + "\n"
    if old == selected:
        print(f"{path.name}: unchanged within {ABS_TOLERANCE:g}, preserving shipped asset")
        return
    print(f"{path.name}: changed metadata or vectors, updating asset")
    path.write_text(data, encoding="utf-8")
