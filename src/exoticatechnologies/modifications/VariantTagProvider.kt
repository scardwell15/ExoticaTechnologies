package exoticatechnologies.modifications

import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import exoticatechnologies.modifications.modules.ShipModules
import org.apache.log4j.Logger
import org.json.JSONException
import org.json.JSONObject
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

/**
 * Stores a ship's (or one station module's) [ShipModifications] as a JSON tag on its variant. The tag is the
 * durable source of truth: it is saved with the variant, copied by every variant clone, and read back from the
 * exact variant instance asked about.
 *
 * ## Modules
 *
 * Each module of a multi-module ship carries its own tag on its own variant. A write lands on the node the caller
 * named and on the same node (same slot path, see [ShipModules]) in every other copy of that ship's tree: the
 * member's variant, the refit screen's working copy, and the display's working clone of a selected module. It is
 * never matched by hullVariantId, which several modules of one ship can share (the Helltrain's five segments).
 */
open class VariantTagProvider : ShipModLoader.Provider {
    companion object {
        private val logger: Logger = Logger.getLogger(VariantTagProvider::class.java)

        @JvmStatic
        private var inst: VariantTagProvider = VariantTagProvider()

        @JvmStatic
        fun getInstance(): VariantTagProvider = inst

        const val EXOTICA_INDICATOR = "$\$EXOTICA$$"
    }

    /** Parsed tag per variant instance; an entry is only used while the variant still carries the same tag. */
    private class Parsed(val tag: String, val mods: ShipModifications)

    private val parsed = WeakHashMap<ShipVariantAPI, Parsed>()

    /** Drops the parse cache. Safe at any time: the next reads re-parse the tags. */
    @Synchronized
    fun clearCache() {
        parsed.clear()
    }

    override fun get(member: FleetMemberAPI, variant: ShipVariantAPI): ShipModifications? = getFromVariant(variant)

    override fun set(member: FleetMemberAPI, variant: ShipVariantAPI, mods: ShipModifications) {
        val tag = EXOTICA_INDICATOR + convertToJson(member, mods)
        writeTag(member, variant, tag, mods)
    }

    override fun remove(member: FleetMemberAPI, variant: ShipVariantAPI) {
        writeTag(member, variant, null, null)
    }

    @Synchronized
    private fun writeTag(member: FleetMemberAPI, variant: ShipVariantAPI, tag: String?, mods: ShipModifications?) {
        for (target in targetsFor(member, variant, forRemoval = tag == null)) {
            removeFromTags(target)
            if (tag != null && mods != null) {
                target.addTag(tag)
                parsed[target] = Parsed(tag, mods)
            } else {
                parsed.remove(target)
            }
        }
    }

    /**
     * The instances a write to [variant] must reach: every instance of the same node of the same ship. A shared
     * stock instance is never written (that would change every ship using that variant); the owning tree is cloned
     * first and the clone is written instead.
     */
    private fun targetsFor(member: FleetMemberAPI, variant: ShipVariantAPI, forRemoval: Boolean): List<ShipVariantAPI> {
        val location = ShipModules.locate(variant, member)
        val out = ArrayList<ShipVariantAPI>(4)
        val seen = Collections.newSetFromMap(IdentityHashMap<ShipVariantAPI, Boolean>())
        // A removal has nothing to write on a shared stock node, so it never needs to clone the tree.
        val instances = if (forRemoval) ShipModules.instancesOf(location) else ShipModules.writableInstancesOf(location)
        for (target in instances) {
            if (!target.isStockVariant && seen.add(target)) out.add(target)
        }
        if (!variant.isStockVariant && seen.add(variant)) out.add(variant)
        if (out.isEmpty() && !forRemoval) {
            logger.warn("Not writing Exotica data to shared stock variant ${variant.hullVariantId} ($location)")
        }
        return out
    }

    private fun findTag(variant: ShipVariantAPI): String? = variant.tags?.firstOrNull { it.startsWith(EXOTICA_INDICATOR) }

    private fun removeFromTags(variant: ShipVariantAPI) {
        val stale = variant.tags?.filter { it.startsWith(EXOTICA_INDICATOR) } ?: return
        for (tag in stale) variant.removeTag(tag)
    }

    /** The modifications stored on exactly this [variant] instance, or null when it carries none. */
    @Synchronized
    fun getFromVariant(variant: ShipVariantAPI): ShipModifications? {
        val tag = findTag(variant)
        if (tag == null) {
            parsed.remove(variant)
            return null
        }
        parsed[variant]?.let { if (it.tag == tag) return it.mods }
        val mods = convertFromJson(tag.substring(EXOTICA_INDICATOR.length))
        parsed[variant] = Parsed(tag, mods)
        return mods
    }

    fun convertFromJson(json: String): ShipModifications {
        try {
            return ShipModifications(JSONObject(json))
        } catch (ex: JSONException) {
            throw RuntimeException("Failed to load Exotica modifications object from variant tags.", ex)
        }
    }

    fun convertToJson(member: FleetMemberAPI, mods: ShipModifications): String {
        try {
            return mods.toJson(member).toString()
        } catch (ex: JSONException) {
            throw RuntimeException("Failed to save Exotica object.", ex)
        }
    }
}
