package exoticatechnologies.util

import com.fs.starfarer.api.campaign.CampaignFleetAPI
import com.fs.starfarer.api.characters.PersonAPI
import com.fs.starfarer.api.combat.MutableShipStatsAPI
import com.fs.starfarer.api.combat.ShipAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.campaign.fleet.FleetData
import exoticatechnologies.campaign.listeners.CampaignEventListener.Companion.activeFleets
import exoticatechnologies.modifications.modules.ShipModules
import exoticatechnologies.util.FleetMemberUtils.findFleetForVariant

object FleetMemberUtils {
    /**
     * The fleet member a combat [ship] acts as: for a station module that is its ship's ROOT member (modules only
     * have transient members of their own), found by variant instance through [ShipModules].
     */
    @JvmStatic
    fun findMemberFromShip(ship: ShipAPI): FleetMemberAPI? {
        ShipModules.locate(ship).ship.rootMember?.let { return it }
        return ship.fleetMember ?: findMemberForStats(ship.mutableStats)
    }

    /**
     * The fleet member [stats] act for: for a station module's stats that is its ship's ROOT member, found by
     * variant instance through [ShipModules]. Stats without a member (e.g. `statsForOpCosts`) fall back to a scan
     * of the active fleets.
     */
    @JvmStatic
    fun findMemberForStats(stats: MutableShipStatsAPI): FleetMemberAPI? {
        val hint = stats.fleetMember ?: (stats.entity as? ShipAPI)?.fleetMember
        stats.variant?.let { variant ->
            ShipModules.locate(variant, hint).ship.rootMember?.let { return it }
        }
        if (hint != null) return hint

        //note: this looks awful, but it actually doesn't go into this loop all that often.
        for (fleet in activeFleets) {
            val fm = searchFleetForStats(fleet, stats)
            if (fm != null) {
                return fm
            }
        }
        return null
    }

    private fun searchFleetForStats(fleet: CampaignFleetAPI?, stats: MutableShipStatsAPI): FleetMemberAPI? {
        if (fleet == null) {
            return null
        }
        for (member in fleet.fleetData.membersListCopy) {
            if (member.isFighterWing) continue
            val memberStats = member.stats
            if (memberStats === stats) {
                return member
            } else if (stats.entity != null && memberStats.entity === stats.entity) {
                return member
            } else if (stats.fleetMember != null && stats.fleetMember === member) {
                return member
            } else if (stats.variant != null && member.variant === stats.variant) {
                return member
            } else {
                var opStats: MutableShipStatsAPI? = null
                try {
                    opStats = member.variant.statsForOpCosts
                } catch (ex: Throwable) {
                    // do nothing
                }
                if (opStats != null) {
                    if (opStats === stats) {
                        return member
                    } else if (stats.entity != null && opStats.entity === stats.entity) {
                        return member
                    } else if (stats.fleetMember != null && opStats.fleetMember === stats.fleetMember) {
                        return member
                    } else if (stats.variant != null && opStats.variant === stats.variant) {
                        return member
                    }
                }
            }
            val shipVariant = member.variant
            for (moduleVariantId in shipVariant.stationModules.keys) {
                val moduleVariant = shipVariant.getModuleVariant(moduleVariantId)
                var moduleStats: MutableShipStatsAPI?
                moduleStats = try {
                    moduleVariant.statsForOpCosts
                } catch (ex: Throwable) {
                    continue
                }
                if (moduleStats != null) {
                    if (moduleStats === stats) {
                        return member
                    } else if (stats.entity != null && stats.entity === moduleStats.entity) {
                        return member
                    } else if (stats.fleetMember != null && moduleStats.fleetMember === stats.fleetMember) {
                        return member
                    }
                }
            }
        }
        return null
    }

    fun findFleetForVariant(variant: ShipVariantAPI, member: FleetMemberAPI): CampaignFleetAPI? {
        member.fleetData?.fleet?.let {
            return it
        }

        member.fleetCommander?.fleet?.let {
            return it
        }

        member.captain?.fleet?.let {
            return it
        }

        return activeFleets //do not remove the filterNotNull
            .filterNotNull()
            .firstOrNull { fleet ->
            fleet.membersWithFightersCopy?.any { member ->
                member.variant.stationModules.keys.any {
                    member.variant.getModuleVariant(it) == variant }
            } ?: false
        }
    }

    /**
     * Gets commander from [member] by either doing [FleetMemberAPI.getFleetCommander]
     * and if that is null, it tries going through [CampaignFleetAPI]. Bails out if
     * [CampaignFleetAPI.getFleetData] is null to avoid NPE.
     *
     * @param member the member to look up the Fleet Commander for
     * @return the fleet commander if found (and has fleet data) or null
     */
    fun getFleetCommander(member: FleetMemberAPI): PersonAPI? {
        var fleetCommander = member.fleetCommander
        if (member.fleetCommander == null) {
            fleetCommander = if (member.fleetData != null) {
                member.fleetData.commander
            } else {
                // Since '.commander' or `.getCommander()` goes through fleet data, check again
//                findFleetForVariant(member.variant, member)?.commander
                // relevant code from CampaignFleetAPI:
                // public Person getCommander() {
                //     return this.fleetData.getCommander();
                // }
                val campaignFleet = findFleetForVariant(member.variant, member)

                if (campaignFleet?.fleetData != null) {
                    campaignFleet.commander
                } else {
                    null
                }
            }
        }

        return fleetCommander
    }

}

fun FleetMemberAPI.getFleetModuleSafe(): CampaignFleetAPI? {
    return findFleetForVariant(this.variant, this)
}

val CampaignFleetAPI?.membersWithFightersCopySafe: List<FleetMemberAPI>
    get() = if (this == null || this?.fleetData == null || this?.fleetData?.fleet == null || this?.fleetData?.fleet?.fleetData == null) {
        // sometimes we get weird problems here while loading a game so apply caution
        // SAFETY NET - MUST check for fleet data first before proceeding further
        // because fleet.membersWithFightersCopy implicitly queries fleetData
        listOf()
    } else {
        //FIXME the next time it blows up in here, get rid of all this nonsense and just replace it with
        // something like `return try { ... } catch (NullPointerException npe) { listOf() }`
        this?.let {
            // lets try something different now....
            val realFleetData = it.fleetData as FleetData
            // if realFleetData.sortedMembersWithoutNullFighters is null - return empty list
            if (realFleetData.sortedMembers != null) {
                it.membersWithFightersCopy?.let {
                    it
                }
            } else {
                // invoking FleetDataAPI or CampaignFleetAPI.membersWithFightersCopy will implicitly invoke
                // FleetData.sortedMembersWithoutNullWithFighters, and check if it's empty.
                // If it happens to be null - return an empty list.
                listOf()
            }
            // if 'this' or 'this.membersWithFightersCopy' was null, just return an empty list
            // because FleetData.sortedMembersWithoutNullWithFighters might still be null ...
        } ?: listOf()
    }
