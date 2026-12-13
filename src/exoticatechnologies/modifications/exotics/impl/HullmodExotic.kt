package exoticatechnologies.modifications.exotics.impl

import com.fs.starfarer.api.combat.MutableShipStatsAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.ui.UIComponentAPI
import exoticatechnologies.hullmods.ExoticaTechHM
import exoticatechnologies.hullmods.exotics.ExoticHullmod
import exoticatechnologies.hullmods.exotics.ExoticHullmodLookup
import exoticatechnologies.modifications.ShipModFactory
import exoticatechnologies.modifications.ShipModLoader
import exoticatechnologies.modifications.modules.ModuleLocation
import exoticatechnologies.modifications.modules.ShipModules
import exoticatechnologies.modifications.modules.ShipRef
import exoticatechnologies.modifications.ShipModifications
import exoticatechnologies.modifications.exotics.Exotic
import exoticatechnologies.modifications.exotics.ExoticData
import exoticatechnologies.util.*
import org.apache.log4j.Level
import org.apache.log4j.Logger
import org.json.JSONObject
import java.awt.Color

/**
 * Base class denoting a type of [Exotic] whose main purpose is to install a [ExoticHullmod] with the ID of [hullmodId]
 * since that's where all of it's functionality lies.
 *
 * It's a bridge between a concrete [Exotic] implementation and it's corresponding [ExoticHullmod]
 */
open class HullmodExotic(
        key: String,
        settingsObj: JSONObject,
        private val hullmodId: String,
        private val statDescriptionKey: String,
        override var color: Color,
) : Exotic(key, settingsObj) {
    private val logger: Logger = Logger.getLogger(HullmodExotic::class.java)
    private val exoticHullmod: ExoticHullmod
        get() {
            val exoticHullmodOptional = ExoticHullmodLookup.getFromMap(hullmodId)
            return if (exoticHullmodOptional.isPresent()) {
                exoticHullmodOptional.get()
            } else {
                throw IllegalStateException("No ExoticHullmod with ID ${hullmodId} found in ExoticHullmodLookup !!!")
            }
        }

    override fun showWarningIfApplyingFromRefitScreen() = false

    /**
     * Whether this [HullmodExotic] installs its hullmod on the whole ship (every module) or only on the
     * module it was installed on.
     *
     * This controls *install extent* and is separate from [shouldShareEffectToOtherModules], which governs
     * whether an exotic owned by one module applies its effects (e.g. [applyExoticToStats]) to other modules.
     * A [HullmodExotic] can therefore install its hullmod on a single module while still sharing its effects
     * ship-wide.
     *
     * @return true if the hullmod should be installed on all modules of the ship, false if only on the owning module
     */
    open fun installsOnWholeShip(): Boolean = false

    override fun onInstall(member: FleetMemberAPI) {
        val variant = member.variant ?: return
        val acting = ShipModules.locate(variant, member)
        val ship = ShipModules.makeWritable(acting.ship)

        for (path in targetPaths(ship, acting)) {
            val node = ShipModules.nodeAt(ship.rootVariant, path) ?: continue
            if (node.isStockVariant) continue
            val location = ModuleLocation(ship, path)

            // The install method already put this exotic into the acting node's modifications; the other nodes of
            // a whole-ship install get it here, if they have room for it.
            val mods = ShipModLoader.get(member, node) ?: ShipModifications().also {
                it.bandwidth = ShipModFactory.generateBandwidth(member)
            }
            if (!mods.shouldAllowInstallation(member, this)) {
                logIfOverMinLogLevel("Not installing $key on ${node.hullVariantId} at $path: exotic limit reached", Level.WARN)
                continue
            }
            if (!mods.hasExotic(this)) {
                mods.putExotic(ExoticData(key))
                ShipModLoader.set(member, node, mods)
            }
            for (instance in ShipModules.instancesOf(location)) {
                if (!instance.isStockVariant && !instance.hasHullMod(hullmodId)) instance.addPermaMod(hullmodId)
            }
        }

        ExoticaTechHM.addToFleetMember(member, variant)
    }

    override fun onDestroy(member: FleetMemberAPI) {
        val variant = member.variant ?: return
        val acting = ShipModules.locate(variant, member)
        val ship = acting.ship

        for (path in targetPaths(ship, acting)) {
            val node = ShipModules.nodeAt(ship.rootVariant, path) ?: continue
            removeFromNode(member, ModuleLocation(ship, path))
            if (path == acting.path) continue
            // Other nodes of a whole-ship install lose the exotic here; the destroy method handles the acting node.
            ShipModLoader.get(member, node)?.let { mods ->
                if (mods.hasExotic(this)) {
                    mods.removeExotic(this)
                    ShipModLoader.set(member, node, mods)
                }
            }
        }
        // The destroy method stores the acting node's data and re-syncs the Exotica hullmod after this returns.
    }

    override fun onPostDestroy(member: FleetMemberAPI, variant: ShipVariantAPI, mods: ShipModifications) {
        super.onPostDestroy(member, variant, mods)
        // The destroy method rewrote the acting node's data after onDestroy; strip any hullmod that survived on
        // an instance of a node that no longer has this exotic.
        val acting = ShipModules.locate(variant, member)
        for (path in targetPaths(acting.ship, acting)) {
            val node = ShipModules.nodeAt(acting.ship.rootVariant, path) ?: continue
            if (ShipModLoader.get(member, node)?.hasExotic(this) == true) continue
            removeFromNode(member, ModuleLocation(acting.ship, path))
        }
        if (!variant.isStockVariant && mods.hasExotic(this).not()) removeHullmodFromVariant(variant)
    }

    /** The nodes this exotic's hullmod goes on: every node of the ship, or just the acting node. */
    private fun targetPaths(ship: ShipRef, acting: ModuleLocation): List<List<String>> =
        if (installsOnWholeShip()) ShipModules.nodesOf(ship.rootVariant).map { it.path } else listOf(acting.path)

    /** Removes this exotic's hullmod, and its stat effects, from every instance of the node at [location]. */
    private fun removeFromNode(member: FleetMemberAPI, location: ModuleLocation) {
        val lookup = ExoticHullmodLookup.getFromMap(hullmodId)
        val exoticHullmod: ExoticHullmod? = if (lookup.isPresent()) lookup.get() else null
        for (instance in ShipModules.instancesOf(location)) {
            if (instance.isStockVariant) continue
            removeHullmodFromVariant(instance)
            if (exoticHullmod != null) {
                runCatching { instance.statsForOpCosts }.getOrNull()?.let { stats ->
                    exoticHullmod.removeEffectsBeforeShipCreation(instance.hullSpec.hullSize, stats, hullmodId)
                }
            }
        }
        if (exoticHullmod != null && !location.isModule) {
            for (rootMember in listOfNotNull(location.ship.rootMember, member).distinct()) {
                rootMember.stats?.let { exoticHullmod.removeEffectsBeforeShipCreation(rootMember.hullSpec.hullSize, it, hullmodId) }
            }
        }
    }

    private fun removeHullmodFromVariant(variant: ShipVariantAPI) {
        variant.removePermaMod(hullmodId)
        variant.removeMod(hullmodId)
        variant.removeSuppressedMod(hullmodId)
    }

    override fun applyExoticToStats(
            id: String,
            stats: MutableShipStatsAPI,
            member: FleetMemberAPI,
            mods: ShipModifications,
            exoticData: ExoticData
    ) {
        onInstall(member)
    }

    override fun modifyToolTip(
            tooltip: TooltipMakerAPI,
            title: UIComponentAPI,
            member: FleetMemberAPI,
            mods: ShipModifications,
            exoticData: ExoticData,
            expand: Boolean
    ) {
        if (expand) {
            StringUtils
                    .getTranslation(key, statDescriptionKey)
                    .addToTooltip(tooltip, title)
        }
    }

    fun getHullmodId(): String {
        return hullmodId
    }

    private fun logIfOverMinLogLevel(logMsg: String, logLevel: Level) {
        shouldLog(
                logMsg = logMsg,
                logger = logger,
                logLevel = logLevel,
                minLogLevel = MIN_LOG_LEVEL
        )
    }

    companion object {
        val MIN_LOG_LEVEL: Level = Level.WARN
    }
}
