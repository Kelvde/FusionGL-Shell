package androidx.collection

/** 替代 androidx.collection.ArrayMap（纯 Kotlin 实现，兼容 MutableMap 用法） */
class ArrayMap<K, V> : MutableMap<K, V> {
    private val keyList = ArrayList<K>()
    private val valueList = ArrayList<V>()

    override val size: Int get() = keyList.size
    override fun containsKey(key: K): Boolean = keyList.contains(key)
    override fun containsValue(value: V): Boolean = valueList.contains(value)
    override fun get(key: K): V? = keyList.indexOf(key).let { if (it >= 0) valueList[it] else null }
    override fun isEmpty(): Boolean = keyList.isEmpty()

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() {
            val m = LinkedHashMap<K, V>()
            keyList.forEachIndexed { i, k -> m[k] = valueList[i] }
            return m.entries
        }
    override val keys: MutableSet<K> get() = LinkedHashSet(keyList)
    override val values: MutableCollection<V> get() = ArrayList(valueList)

    override fun clear() { keyList.clear(); valueList.clear() }
    override fun put(key: K, value: V): V? {
        val i = keyList.indexOf(key)
        return if (i >= 0) valueList.set(i, value) else {
            keyList.add(key); valueList.add(value); null
        }
    }
    override fun putAll(from: Map<out K, V>) { from.forEach { (k, v) -> put(k, v) } }
    override fun remove(key: K): V? {
        val i = keyList.indexOf(key)
        if (i < 0) return null
        keyList.removeAt(i)
        return valueList.removeAt(i)
    }
}
