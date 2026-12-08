package dev.permissionkit

internal object RequestPlanner {
    /** Adds the dependencies that still need requesting (first supported alternative that is not already satisfied). */
    fun expand(
        requested: Set<Permission>,
        states: Map<Permission, PermissionResult>,
        deps: Map<Permission, List<Dependency>>,
    ): Set<Permission> {
        val result = LinkedHashSet(requested)
        val queue = ArrayDeque(requested)
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            for (dep in deps[p].orEmpty()) {
                if (dep.anyOf.any { states[it]?.hasAccess == true || it in result }) continue
                val pick = dep.anyOf.firstOrNull { states[it] != PermissionResult.Unsupported } ?: continue
                if (result.add(pick)) queue.addLast(pick)
            }
        }
        return result
    }

    /** Topological layers: everything in layer N may only be requested after layers < N finished. */
    fun stages(perms: Set<Permission>, deps: Map<Permission, List<Dependency>>): List<Set<Permission>> {
        val level = HashMap<Permission, Int>()
        val visiting = HashSet<Permission>()
        fun levelOf(p: Permission): Int {
            level[p]?.let { return it }
            check(visiting.add(p)) { "Permission dependency cycle at $p" }
            var l = 0
            for (d in deps[p].orEmpty()) for (a in d.anyOf) if (a in perms) l = maxOf(l, levelOf(a) + 1)
            visiting.remove(p)
            level[p] = l
            return l
        }
        perms.forEach { levelOf(it) }
        val byLevel = perms.groupBy { level.getValue(it) }
        return byLevel.keys.sorted().map { byLevel.getValue(it).toSet() }
    }

    fun dependenciesSatisfied(p: Permission, states: Map<Permission, PermissionResult>, deps: Map<Permission, List<Dependency>>): Boolean =
        deps[p].orEmpty().all { d -> d.anyOf.any { states[it]?.hasAccess == true } }

    fun validate(deps: Map<Permission, List<Dependency>>) {
        stages(deps.keys + deps.values.flatMap { it.flatMap { d -> d.anyOf } }, deps)
    }
}
