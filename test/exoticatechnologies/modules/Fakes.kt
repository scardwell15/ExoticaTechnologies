package exoticatechnologies.modules

import com.fs.starfarer.api.combat.ShipHullSpecAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.api.loading.VariantSource
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * Minimal in-memory stand-ins for the game's variant and fleet member, built on [Proxy] so the topology and tag
 * code can run without a game. They follow `HullVariantSpec`'s module behaviour (0.98a-RC8): a slot without a
 * stored module variant returns the one shared stock instance, and `setModuleVariant` does not store a stock
 * variant.
 */
class FakeVariant private constructor(
    val hullId: String,
    var id: String,
    var source: VariantSource,
) : InvocationHandler {
    val tags = LinkedHashSet<String>()
    val permaMods = LinkedHashSet<String>()
    val suppressed = LinkedHashSet<String>()
    val stationModules = LinkedHashMap<String, String>()
    val moduleVariants = HashMap<String, ShipVariantAPI>()
    /** What an unstored slot hands back: the shared stock variant for that slot's module id. */
    var stockLookup: (String) -> ShipVariantAPI? = { null }
    lateinit var proxy: ShipVariantAPI
        private set

    companion object {
        fun create(hullId: String, id: String, source: VariantSource = VariantSource.REFIT): ShipVariantAPI {
            val handler = FakeVariant(hullId, id, source)
            handler.proxy = Proxy.newProxyInstance(
                FakeVariant::class.java.classLoader, arrayOf(ShipVariantAPI::class.java), handler
            ) as ShipVariantAPI
            return handler.proxy
        }

        fun of(v: ShipVariantAPI): FakeVariant = Proxy.getInvocationHandler(v) as FakeVariant

        private fun hullSpec(hullId: String): ShipHullSpecAPI =
            Proxy.newProxyInstance(FakeVariant::class.java.classLoader, arrayOf(ShipHullSpecAPI::class.java)) { p, m, a ->
                when (m.name) {
                    "getHullId", "getBaseHullId" -> hullId
                    "hashCode" -> System.identityHashCode(p)
                    "equals" -> p === a?.get(0)
                    "toString" -> "HullSpec($hullId)"
                    else -> null
                }
            } as ShipHullSpecAPI
    }

    private val spec by lazy { hullSpec(hullId) }

    override fun invoke(p: Any, m: Method, a: Array<out Any?>?): Any? = when (m.name) {
        "getHullVariantId" -> id
        "setHullVariantId" -> { id = a!![0] as String; null }
        "getHullSpec" -> spec
        "getSource" -> source
        "setSource" -> { source = a!![0] as VariantSource; null }
        "isStockVariant" -> source == VariantSource.STOCK
        "setOriginalVariant" -> null
        "getTags" -> tags
        "addTag" -> { tags.add(a!![0] as String); null }
        "removeTag" -> { tags.remove(a!![0] as String); null }
        "hasTag" -> tags.contains(a!![0] as String)
        "getStationModules" -> stationModules
        "getModuleVariant" -> {
            val slot = a!![0] as String
            moduleVariants[slot] ?: stationModules[slot]?.let { stockLookup(it) }
        }
        "setModuleVariant" -> {
            val slot = a!![0] as String
            val v = a[1] as ShipVariantAPI?
            if (v == null) moduleVariants.remove(slot)
            else if (!v.isStockVariant) {
                moduleVariants[slot] = v
                stationModules[slot] = v.hullVariantId
            } else moduleVariants.remove(slot)
            null
        }
        "addPermaMod" -> { permaMods.add(a!![0] as String); null }
        "removePermaMod", "removeMod" -> { permaMods.remove(a!![0] as String); null }
        "removeSuppressedMod" -> { suppressed.remove(a!![0] as String); null }
        "getSuppressedMods" -> suppressed
        "hasHullMod" -> permaMods.contains(a!![0] as String)
        "getHullMods" -> LinkedHashSet(permaMods)
        "getStatsForOpCosts" -> null
        "clone" -> cloneVariant()
        "hashCode" -> System.identityHashCode(p)
        "equals" -> p === a?.get(0)
        "toString" -> "FakeVariant($id@${Integer.toHexString(System.identityHashCode(p))})"
        else -> throw UnsupportedOperationException("FakeVariant.${m.name}")
    }

    /** Deep clone like `HullVariantSpec.clone()`: tags, hullmods and stored module variants are copied. */
    private fun cloneVariant(): ShipVariantAPI {
        val copy = create(hullId, id, source)
        val c = of(copy)
        c.tags.addAll(tags)
        c.permaMods.addAll(permaMods)
        c.suppressed.addAll(suppressed)
        c.stationModules.putAll(stationModules)
        c.stockLookup = stockLookup
        for ((slot, v) in moduleVariants) c.moduleVariants[slot] = v.clone()
        return copy
    }
}

class FakeMember private constructor(var variant: ShipVariantAPI, val name: String?) : InvocationHandler {
    val id: String = UUID.randomUUID().toString()
    var statsUpdates = 0

    companion object {
        fun create(variant: ShipVariantAPI, name: String? = "ISS Test"): FleetMemberAPI =
            Proxy.newProxyInstance(
                FakeMember::class.java.classLoader, arrayOf(FleetMemberAPI::class.java), FakeMember(variant, name)
            ) as FleetMemberAPI
    }

    override fun invoke(p: Any, m: Method, a: Array<out Any?>?): Any? = when (m.name) {
        "getId" -> id
        "getVariant" -> variant
        "setVariant" -> { variant = a!![0] as ShipVariantAPI; null }
        "getShipName" -> name
        "getHullId" -> FakeVariant.of(variant).hullId
        "isFighterWing" -> false
        "getStats" -> null
        "updateStats" -> { statsUpdates++; null }
        "getFleetData" -> null
        "hashCode" -> System.identityHashCode(p)
        "equals" -> p === a?.get(0)
        "toString" -> "FakeMember($name/$id)"
        else -> throw UnsupportedOperationException("FakeMember.${m.name}")
    }
}

/** Builds ED Shipyards Helltrain-shaped trees: a root with five segment slots that all hold the same variant id. */
object Helltrain {
    const val ROOT_HULL = "edshipyard_helltrain"
    const val ROOT_ID = "edshipyard_helltrain_warfreighter"
    const val SEGMENT_HULL = "edshipyard_helltrain_combatfreighter"
    const val SEGMENT_ID = "edshipyard_helltrain_combatfreighter_standard"

    /** Slot order of the vanilla .variant file. */
    val SLOTS = listOf("SEGMENT5", "SEGMENT4", "SEGMENT3", "SEGMENT2", "SEGMENT1")

    /** A tree whose segments are private clones (what the refit / Exotica leave behind). */
    fun fixedTree(): ShipVariantAPI {
        val root = FakeVariant.create(ROOT_HULL, ROOT_ID)
        for (slot in SLOTS) root.setModuleVariant(slot, FakeVariant.create(SEGMENT_HULL, SEGMENT_ID))
        return root
    }

    /** A tree nobody cloned yet: every slot hands back the same shared stock segment instance. */
    fun unfixedTree(sharedStockSegment: ShipVariantAPI): ShipVariantAPI {
        val root = FakeVariant.create(ROOT_HULL, ROOT_ID)
        val fake = FakeVariant.of(root)
        for (slot in SLOTS) fake.stationModules[slot] = SEGMENT_ID
        fake.stockLookup = { if (it == SEGMENT_ID) sharedStockSegment else null }
        return root
    }

    fun sharedStockSegment(): ShipVariantAPI = FakeVariant.create(SEGMENT_HULL, SEGMENT_ID, VariantSource.STOCK)
}

/** A [com.fs.starfarer.api.SettingsAPI] that answers every call with a neutral default, enough for `Misc`'s static init. */
object DefaultSettings {
    fun install() {
        if (com.fs.starfarer.api.Global.getSettings() != null) return
        val settings = Proxy.newProxyInstance(
            DefaultSettings::class.java.classLoader, arrayOf(com.fs.starfarer.api.SettingsAPI::class.java)
        ) { p, m, a ->
            when {
                m.name == "hashCode" -> System.identityHashCode(p)
                m.name == "equals" -> p === a?.get(0)
                m.returnType == java.lang.Boolean.TYPE -> false
                m.returnType == Integer.TYPE -> 0
                m.returnType == java.lang.Float.TYPE -> 0f
                m.returnType == java.lang.Long.TYPE -> 0L
                m.returnType == java.lang.Double.TYPE -> 0.0
                m.returnType == String::class.java -> ""
                m.returnType == java.awt.Color::class.java -> java.awt.Color.WHITE
                else -> null
            }
        } as com.fs.starfarer.api.SettingsAPI
        com.fs.starfarer.api.Global.setSettings(settings)
    }
}
