package dev.kira.ui.designsystem.components

/**
 * Lightweight KMP mutual-exclusion lock for UI caches (JVM monitor on Android/Desktop,
 * kernel-backed [NSRecursiveLock] on iOS).
 */
expect class UiCacheLock() {
    fun <T> withLock(block: () -> T): T
}

/**
 * Zero-copy O(1) bounded LRU cache backed by an intrusive doubly-linked list + [HashMap].
 * Callers must synchronize access externally (e.g. with [UiCacheLock]).
 */
internal class KiraLruCache<K, V>(
    private val maxEntries: Int,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private class Node<K, V>(
        val key: K,
        var value: V,
        var prev: Node<K, V>? = null,
        var next: Node<K, V>? = null,
    )

    private val map = HashMap<K, Node<K, V>>(maxEntries.coerceAtMost(256) * 2)
    private var head: Node<K, V>? = null // MRU
    private var tail: Node<K, V>? = null // LRU

    val size: Int get() = map.size

    fun get(key: K): V? {
        val node = map[key] ?: return null
        moveToHead(node)
        return node.value
    }

    fun peek(key: K): V? = map[key]?.value

    fun put(key: K, value: V) {
        val existing = map[key]
        if (existing != null) {
            existing.value = value
            moveToHead(existing)
            return
        }
        val node = Node(key, value)
        map[key] = node
        addToHead(node)
        if (map.size > maxEntries) {
            val evicted = tail
            if (evicted != null) {
                unlink(evicted)
                map.remove(evicted.key)
            }
        }
    }

    fun remove(key: K): V? {
        val node = map.remove(key) ?: return null
        unlink(node)
        return node.value
    }

    fun clear() {
        map.clear()
        head = null
        tail = null
    }

    private fun addToHead(node: Node<K, V>) {
        node.prev = null
        node.next = head
        head?.prev = node
        head = node
        if (tail == null) {
            tail = node
        }
    }

    private fun moveToHead(node: Node<K, V>) {
        if (node === head) return
        unlink(node)
        addToHead(node)
    }

    private fun unlink(node: Node<K, V>) {
        val p = node.prev
        val n = node.next
        if (p != null) {
            p.next = n
        } else {
            head = n
        }
        if (n != null) {
            n.prev = p
        } else {
            tail = p
        }
        node.prev = null
        node.next = null
    }
}
