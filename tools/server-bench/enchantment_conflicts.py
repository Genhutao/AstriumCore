"""Resolve declared enchantment exclusions from the local registry and tag exports."""


def _key(value):
    if not isinstance(value, str):
        raise ValueError(f'Expected registry key, got {value!r}')
    return value.removeprefix('minecraft:')


def resolve_conflicts(entries, tags):
    """A declaration excludes its owner from each named target, never the targets from one another."""
    graph = {_key(row['name']): set() for row in entries}
    if len(graph) != len(entries):
        raise ValueError('Duplicate enchantment key')

    def members(value, path=()):
        if value is None:
            return
        if isinstance(value, list):
            for child in value:
                yield from members(child, path)
        elif isinstance(value, str) and value.startswith('#'):
            name = _key(value[1:])
            if name not in tags or name in path:
                raise ValueError(f'Missing or cyclic enchantment tag #{name}')
            yield from members(tags[name], (*path, name))
        else:
            target = _key(value)
            if target not in graph:
                raise ValueError(f'Unknown enchantment {target}')
            yield target

    for row in entries:
        source = _key(row['name'])
        for target in members(row['exclusiveSet']):
            if source != target:
                graph[source].add(target)
                graph[target].add(source)
    return {key: sorted(values) for key, values in graph.items()}
