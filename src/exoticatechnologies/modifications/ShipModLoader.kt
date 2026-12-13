package exoticatechnologies.modifications

import com.fs.starfarer.api.combat.MutableShipStatsAPI
import com.fs.starfarer.api.combat.ShipAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial
import exoticatechnologies.modifications.modules.ModuleLocation
import exoticatechnologies.modifications.modules.ShipModules
import exoticatechnologies.modifications.modules.ShipRef

/**
 * Reads and writes [ShipModifications].
 *
 * Every variant node (a ship root, or one station module of a multi-module ship) has its own modifications. The
 * variant tag ([VariantTagProvider]) is the primary store; the two older stores are keyed by fleet member only
 * and therefore only ever answer for a ship root, never for one of its modules.
 *
 * Whole-ship reads ([getWholeShipMods]) collect the modifications of every node of the ship's tree, found by
 * variant instance through [ShipModules].
 */
class ShipModLoader {
    private val tagProvider: VariantTagProvider = VariantTagProvider.getInstance()
    private val rootOnlyProviders: List<Provider> = listOf(ZigguratDataProvider.inst, PersistentDataProvider.inst)

    private fun getData(member: FleetMemberAPI, variant: ShipVariantAPI): ShipModifications? {
        tagProvider.get(member, variant)?.let { return it }
        if (!isRootOf(member, variant)) return null
        return rootOnlyProviders.firstNotNullOfOrNull { it.get(member, variant) }
    }

    private fun saveData(member: FleetMemberAPI, variant: ShipVariantAPI, mods: ShipModifications) {
        tagProvider.set(member, variant, mods)
        if (!isRootOf(member, variant)) return
        for (provider in rootOnlyProviders) {
            if (!provider.setOnlyIfFirst()) provider.set(member, variant, mods)
        }
    }

    private fun removeData(member: FleetMemberAPI, variant: ShipVariantAPI) {
        tagProvider.remove(member, variant)
        if (!isRootOf(member, variant)) return
        rootOnlyProviders.forEach { it.remove(member, variant) }
    }

    /** Whether [variant] is [member]'s own ship root (as opposed to one of its station modules). */
    private fun isRootOf(member: FleetMemberAPI, variant: ShipVariantAPI): Boolean {
        if (variant === member.variant) return !ShipModules.isModule(variant, member)
        return !ShipModules.locate(variant, member).isModule
    }

    private fun wholeShip(ship: ShipRef): List<ShipModifications> {
        val result = ArrayList<ShipModifications>(4)
        val member = ship.rootMember
        for (node in ShipModules.nodesOf(ship.rootVariant)) {
            val mods = if (member != null) getData(member, node.variant) else tagProvider.getFromVariant(node.variant)
            mods?.let { result.add(it) }
        }
        return result
    }

    companion object {
        private val inst = ShipModLoader()

        /** The modifications stored on [variant] (a ship root or one module), or null when it has none. */
        @JvmStatic
        @Synchronized
        fun get(member: FleetMemberAPI, variant: ShipVariantAPI): ShipModifications? = inst.getData(member, variant)

        /** Stores [mods] on [variant] and on the same node of every other copy of its ship's tree. */
        @JvmStatic
        @Synchronized
        fun set(member: FleetMemberAPI, variant: ShipVariantAPI, mods: ShipModifications) = inst.saveData(member, variant, mods)

        /** Removes the modifications of [variant] (one node only). */
        @JvmStatic
        @Synchronized
        fun remove(member: FleetMemberAPI, variant: ShipVariantAPI) = inst.removeData(member, variant)

        /** Removes the modifications of every node of [member]'s ship. */
        @JvmStatic
        @Synchronized
        fun removeWholeShip(member: FleetMemberAPI) {
            val root = member.variant ?: return
            val ship = ShipModules.shipOf(root, member)
            for (node in ShipModules.nodesOf(ship.rootVariant)) {
                if (node.variant.isStockVariant) continue
                inst.removeData(member, node.variant)
            }
        }

        @JvmStatic
        @Synchronized
        fun getForSpecialData(shipData: ShipRecoverySpecial.PerShipData): ShipModifications? {
            if (shipData.getVariant() != null) {
                val mods = VariantTagProvider.getInstance().getFromVariant(shipData.getVariant())
                if (mods != null) {
                    return mods
                }
            }

            if (shipData.fleetMemberId != null) {
                val mods = PersistentDataProvider.inst.getFromId(shipData.fleetMemberId)
                if (mods != null) {
                    return mods
                }
            }

            return null
        }

        @JvmStatic
        @Synchronized
        fun getFromVariant(variant: ShipVariantAPI): ShipModifications? = VariantTagProvider.getInstance().getFromVariant(variant)

        /** Modifications of every node of [ship]. */
        @JvmStatic
        @Synchronized
        fun getWholeShipMods(ship: ShipRef): List<ShipModifications> = inst.wholeShip(ship)

        /** Modifications of every node of the ship [variant] belongs to ([member] helps place it). */
        @JvmStatic
        @Synchronized
        fun getWholeShipMods(member: FleetMemberAPI?, variant: ShipVariantAPI): List<ShipModifications> =
            inst.wholeShip(ShipModules.shipOf(variant, member))

        /** Modifications of every node of the ship [location] is in. */
        @JvmStatic
        @Synchronized
        fun getWholeShipMods(location: ModuleLocation): List<ShipModifications> = inst.wholeShip(location.ship)

        @JvmStatic
        @Synchronized
        fun getAllForShipAPI(ship: ShipAPI): List<ShipModifications> = inst.wholeShip(ShipModules.locate(ship).ship)

        @JvmStatic
        @Synchronized
        fun getAllForStats(stats: MutableShipStatsAPI): List<ShipModifications> =
            inst.wholeShip(ShipModules.shipOf(stats.variant, stats.fleetMember))
    }

    interface Provider {
        fun get(member: FleetMemberAPI, variant: ShipVariantAPI): ShipModifications?
        fun set(member: FleetMemberAPI, variant: ShipVariantAPI, mods: ShipModifications)
        fun remove(member: FleetMemberAPI, variant: ShipVariantAPI)

        fun setOnlyIfFirst(): Boolean {
            return true
        }
    }
}
