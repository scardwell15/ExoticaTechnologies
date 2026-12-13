package exoticatechnologies.hullmods

import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import exoticatechnologies.modifications.ShipModLoader
import exoticatechnologies.modifications.isActuallyEmpty
import exoticatechnologies.modifications.modules.ModuleLocation
import exoticatechnologies.modifications.modules.ShipModules
import exoticatechnologies.modifications.modules.ShipRef

/**
 * The only code that adds or strips the [ExoticaTechHM] hullmod.
 *
 * The hullmod is on every node of a ship (root and every station module, in every copy of the ship's tree) while
 * any node of that ship has any modification, and on none of them otherwise. Every operation takes one ship,
 * located by variant instance ([ShipModules]), and touches only that ship's variants, so one ship's state can
 * never strip or add the hullmod on another ship.
 */
object ExoticaHullmodSync {
    /**
     * Brings the hullmod on the ship that [variant] belongs to in line with that ship's modifications.
     * [member] is the member the caller acted through (a ship root, or the refit's transient module member).
     */
    @JvmStatic
    fun sync(member: FleetMemberAPI, variant: ShipVariantAPI) {
        val location = ShipModules.locate(variant, member)
        if (ShipModLoader.getWholeShipMods(location).isActuallyEmpty()) {
            strip(location.ship, variant)
        } else {
            apply(location.ship, variant)
        }
        member.updateStats()
        location.ship.rootMember?.let { if (it !== member) it.updateStats() }
    }

    /** Puts the hullmod on every node of [ship]. [extra] is an instance the caller holds that should get it too. */
    @JvmStatic
    @JvmOverloads
    fun apply(ship: ShipRef, extra: ShipVariantAPI? = null) {
        val writable = ShipModules.makeWritable(ship)
        for (instance in allInstances(writable)) {
            if (!instance.isStockVariant && !instance.hasHullMod(ExoticaTechHM.HULLMOD_ID)) {
                instance.addPermaMod(ExoticaTechHM.HULLMOD_ID)
            }
        }
        if (extra != null && !extra.isStockVariant && !extra.hasHullMod(ExoticaTechHM.HULLMOD_ID)) {
            extra.addPermaMod(ExoticaTechHM.HULLMOD_ID)
        }
    }

    /** Removes the hullmod from every node of [ship]. [extra] is an instance the caller holds that should lose it too. */
    @JvmStatic
    @JvmOverloads
    fun strip(ship: ShipRef, extra: ShipVariantAPI? = null) {
        for (instance in allInstances(ship)) {
            if (!instance.isStockVariant) removeFrom(instance)
        }
        if (extra != null && !extra.isStockVariant) removeFrom(extra)
    }

    private fun removeFrom(variant: ShipVariantAPI) {
        if (variant.hasHullMod(ExoticaTechHM.HULLMOD_ID) || variant.suppressedMods.contains(ExoticaTechHM.HULLMOD_ID)) {
            ExoticaTechHM.removeHullModFromVariant(variant)
        }
    }

    /** Every instance of every node of [ship]: each node in each copy of the tree, plus clones placed at a node. */
    private fun allInstances(ship: ShipRef): List<ShipVariantAPI> {
        val out = LinkedHashSet<ShipVariantAPI>()
        for (node in ShipModules.nodesOf(ship.rootVariant)) {
            out.addAll(ShipModules.instancesOf(ModuleLocation(ship, node.path)))
        }
        return out.toList()
    }
}
