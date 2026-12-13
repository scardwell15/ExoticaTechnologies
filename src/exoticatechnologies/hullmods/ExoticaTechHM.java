package exoticatechnologies.hullmods;

import com.fs.starfarer.api.combat.BaseHullMod;
import com.fs.starfarer.api.combat.MutableShipStatsAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import exoticatechnologies.modifications.Modification;
import exoticatechnologies.modifications.ShipModLoader;
import exoticatechnologies.modifications.ShipModifications;
import exoticatechnologies.modifications.ShipModificationsKt;
import exoticatechnologies.modifications.exotics.Exotic;
import exoticatechnologies.modifications.exotics.ExoticData;
import exoticatechnologies.modifications.exotics.ExoticsHandler;
import exoticatechnologies.modifications.modules.ModuleLocation;
import exoticatechnologies.modifications.modules.ShipModules;
import exoticatechnologies.modifications.modules.ShipRef;
import exoticatechnologies.modifications.upgrades.Upgrade;
import exoticatechnologies.modifications.upgrades.UpgradesHandler;
import exoticatechnologies.util.FleetMemberUtils;

import java.awt.*;
import java.util.List;
import java.util.Objects;

/**
 * The "exoticatech" hullmod. It is on every node (root and station modules) of a ship that has any
 * {@link Modification} anywhere, and it is what applies those modifications.
 *
 * <h2>Multi-module ships</h2>
 * Every node carries its own {@link ShipModifications}. For each node the hullmod applies the modifications that
 * node owns, plus the ones other nodes of the same ship share with it (see {@link #shouldSkipModification}).
 * Nodes are placed in their ship by variant instance through {@link ShipModules}; nothing here matches variants
 * by id.
 *
 * <h2>Adding and removing the hullmod</h2>
 * Only {@link ExoticaHullmodSync} adds or strips it, for one located ship at a time: through
 * {@link #addToFleetMember} after an install/removal, and from the ship root's own {@link #advanceInCampaign}. Stat
 * and combat callbacks never change hullmods.
 */
public class ExoticaTechHM extends BaseHullMod {
    public static final String HULLMOD_ID = "exoticatech";
    private static final Color hullmodColor = new Color(94, 206, 226);

    /**
     * Brings the hullmod on the whole ship that {@code variant} belongs to in line with that ship's modifications:
     * added to every node when any node has any, stripped from every node otherwise.
     *
     * @param member  the member the change was made through (a ship root, or the refit's transient module member)
     * @param variant the variant that was changed (a root, a module, or a refit working copy of either)
     */
    public static void addToFleetMember(FleetMemberAPI member, ShipVariantAPI variant) {
        if (member == null || variant == null) return;
        ExoticaHullmodSync.sync(member, variant);
    }

    public static void addToFleetMember(FleetMemberAPI member) {
        addToFleetMember(member, member.getVariant());
    }

    /** Strips the hullmod from every node of {@code member}'s ship. */
    public static void removeFromFleetMember(FleetMemberAPI member) {
        if (member == null || member.getVariant() == null) return;
        ExoticaHullmodSync.strip(ShipModules.shipOf(member.getVariant(), member), member.getVariant());
    }

    public static void removeHullModFromVariant(ShipVariantAPI v) {
        v.removePermaMod(HULLMOD_ID);
        v.removeMod(HULLMOD_ID);
        v.removeSuppressedMod(HULLMOD_ID);
    }

    @Override
    public boolean affectsOPCosts() {
        return false;
    }

    @Override
    public Color getNameColor() {
        return hullmodColor;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Campaign
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public void advanceInCampaign(FleetMemberAPI member, float amount) {
        if (member.getVariant() == null) return;
        ModuleLocation location = ShipModules.locate(member.getVariant(), member);
        // The root runs whole-ship campaign effects once; a module member (if the game ever ticks one) does nothing.
        if (location.isModule()) return;

        ShipRef ship = location.getShip();
        List<ShipModifications> wholeShipMods = ShipModLoader.getWholeShipMods(ship);
        if (ShipModificationsKt.isActuallyEmpty(wholeShipMods)) {
            // Self-heal a stale hullmod, scoped to this ship's own variants.
            ExoticaHullmodSync.strip(ship, member.getVariant());
            return;
        }

        for (ShipModifications shipMods : wholeShipMods) {
            for (Upgrade upgrade : UpgradesHandler.UPGRADES_LIST) {
                if (shipMods.getUpgrade(upgrade) <= 0) continue;
                upgrade.advanceInCampaign(member, shipMods, amount);
            }

            for (Exotic exotic : ExoticsHandler.INSTANCE.getEXOTIC_LIST()) {
                ExoticData data = shipMods.getExoticData(exotic);
                if (data != null) {
                    exotic.advanceInCampaign(member, shipMods, amount, data);
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Which modifications apply to a node
    // ---------------------------------------------------------------------------------------------------------

    /**
     * What one node of a ship sees: its own modifications, every node's modifications, and the root member that
     * effect callbacks receive.
     */
    private static final class NodeContext {
        final FleetMemberAPI member;
        final ShipModifications own;
        final List<ShipModifications> wholeShip;
        final boolean isModule;

        NodeContext(FleetMemberAPI member, ShipModifications own, List<ShipModifications> wholeShip, boolean isModule) {
            this.member = member;
            this.own = own;
            this.wholeShip = wholeShip;
            this.isModule = isModule;
        }

        boolean isEmpty() {
            return own == null && ShipModificationsKt.isActuallyEmpty(wholeShip);
        }

        /** The node that owns {@code exotic}: this node first, otherwise another node of the ship, else null. */
        ShipModifications exoticOwner(Exotic exotic) {
            if (own != null && own.hasExotic(exotic)) return own;
            for (ShipModifications mods : wholeShip) {
                if (mods.hasExotic(exotic)) return mods;
            }
            return null;
        }

        ShipModifications upgradeOwner(Upgrade upgrade) {
            if (own != null && own.hasUpgrade(upgrade)) return own;
            for (ShipModifications mods : wholeShip) {
                if (mods.hasUpgrade(upgrade)) return mods;
            }
            return null;
        }

        boolean owns(ShipModifications owner) {
            return owner == own;
        }
    }

    private static NodeContext contextFor(MutableShipStatsAPI stats) {
        ShipVariantAPI variant = stats.getVariant();
        if (variant == null) return null;
        FleetMemberAPI hint = stats.getFleetMember();
        if (hint == null && stats.getEntity() instanceof ShipAPI) {
            hint = ((ShipAPI) stats.getEntity()).getFleetMember();
        }
        ModuleLocation location = ShipModules.locate(variant, hint);
        FleetMemberAPI member = location.getShip().getRootMember();
        if (member == null) member = hint;
        if (member == null) member = FleetMemberUtils.findMemberForStats(stats);
        if (member == null) return null;

        return new NodeContext(member, ShipModLoader.get(member, variant),
                ShipModLoader.getWholeShipMods(location), location.isModule());
    }

    private static NodeContext contextFor(ShipAPI ship) {
        ShipVariantAPI variant = ship.getVariant();
        if (variant == null) return null;
        ModuleLocation location = ShipModules.locate(ship);
        FleetMemberAPI member = location.getShip().getRootMember();
        if (member == null) member = FleetMemberUtils.findMemberFromShip(ship);
        if (member == null) return null;

        boolean isModule = location.isModule() || ship.isStationModule() || ship.getParentStation() != null;
        return new NodeContext(member, ShipModLoader.get(member, variant),
                ShipModLoader.getWholeShipMods(location), isModule);
    }

    /**
     * Whether a modification should be skipped (not applied) on a combat ship node.
     *
     * @param ship                   the ship/module being processed
     * @param mod                    the modification in question
     * @param thisModuleOwnsIt       whether this node owns the modification
     * @param presentSomewhereOnShip whether any node of the ship has it
     * @param isModule               whether this node is a station module (not the root)
     */
    public boolean shouldSkipModification(
        ShipAPI ship,
        Modification mod,
        boolean thisModuleOwnsIt,
        boolean presentSomewhereOnShip,
        boolean isModule
    ) {
        if (!presentSomewhereOnShip) return true;
        if (thisModuleOwnsIt) return false;
        if (!mod.shouldShareEffectToOtherModules(ship.getParentStation(), ship)) return true;
        if (isModule) {
            return !mod.shouldAffectModule(ship.getParentStation(), ship) && mod.shouldAffectModulesToShareEffectsToOtherModules();
        }
        return false;
    }

    /**
     * Whether a modification should be skipped (not applied) on a node's stats.
     *
     * @see #shouldSkipModification(ShipAPI, Modification, boolean, boolean, boolean)
     */
    public boolean shouldSkipModification(
        MutableShipStatsAPI stats,
        Modification mod,
        boolean thisModuleOwnsIt,
        boolean presentSomewhereOnShip,
        boolean isModule
    ) {
        if (!presentSomewhereOnShip) return true;
        if (thisModuleOwnsIt) return false;
        if (!mod.shouldShareEffectToOtherModules(null, null)) return true;
        if (isModule) {
            return !mod.shouldAffectModule(stats) && mod.shouldAffectModulesToShareEffectsToOtherModules();
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Stats and combat
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public void applyEffectsBeforeShipCreation(ShipAPI.HullSize hullSize, MutableShipStatsAPI stats, String id) {
        NodeContext ctx = contextFor(stats);
        if (ctx == null) return;

        if (ctx.isEmpty()) return;

        for (Exotic exotic : ExoticsHandler.INSTANCE.getEXOTIC_LIST()) {
            ShipModifications owner = ctx.exoticOwner(exotic);
            if (shouldSkipModification(stats, exotic, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            exotic.applyExoticToStats(id, stats, ctx.member, owner, Objects.requireNonNull(owner.getExoticData(exotic)));
        }

        for (Upgrade upgrade : UpgradesHandler.UPGRADES_LIST) {
            ShipModifications owner = ctx.upgradeOwner(upgrade);
            if (shouldSkipModification(stats, upgrade, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            upgrade.applyUpgradeToStats(stats, ctx.member, owner, owner.getUpgrade(upgrade));
        }
    }

    @Override
    public void applyEffectsAfterShipCreation(ShipAPI ship, String id) {
        NodeContext ctx = contextFor(ship);
        if (ctx == null || ctx.isEmpty()) return;

        for (Exotic exotic : ExoticsHandler.INSTANCE.getEXOTIC_LIST()) {
            ShipModifications owner = ctx.exoticOwner(exotic);
            if (shouldSkipModification(ship, exotic, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            exotic.applyToShip(id, ctx.member, ship, owner, Objects.requireNonNull(owner.getExoticData(exotic)));
        }

        for (Upgrade upgrade : UpgradesHandler.UPGRADES_LIST) {
            ShipModifications owner = ctx.upgradeOwner(upgrade);
            if (shouldSkipModification(ship, upgrade, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            upgrade.applyToShip(ctx.member, ship, owner);
        }
    }

    @Override
    public void advanceInCombat(ShipAPI ship, float amount) {
        NodeContext ctx = contextFor(ship);
        if (ctx == null || ctx.isEmpty()) return;

        for (Exotic exotic : ExoticsHandler.INSTANCE.getEXOTIC_LIST()) {
            ShipModifications owner = ctx.exoticOwner(exotic);
            if (shouldSkipModification(ship, exotic, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            exotic.advanceInCombatUnpaused(ship, amount, ctx.member, owner, Objects.requireNonNull(owner.getExoticData(exotic)));
        }

        for (Upgrade upgrade : UpgradesHandler.UPGRADES_LIST) {
            ShipModifications owner = ctx.upgradeOwner(upgrade);
            if (shouldSkipModification(ship, upgrade, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            upgrade.advanceInCombatUnpaused(ship, amount, ctx.member, owner);
        }
    }

    @Override
    public void applyEffectsToFighterSpawnedByShip(ShipAPI fighter, ShipAPI ship, String id) {
        NodeContext ctx = contextFor(ship);
        if (ctx == null || ctx.isEmpty()) return;

        for (Exotic exotic : ExoticsHandler.INSTANCE.getEXOTIC_LIST()) {
            ShipModifications owner = ctx.exoticOwner(exotic);
            if (shouldSkipModification(ship, exotic, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            exotic.applyToFighters(ctx.member, ship, fighter, owner);
        }

        for (Upgrade upgrade : UpgradesHandler.UPGRADES_LIST) {
            ShipModifications owner = ctx.upgradeOwner(upgrade);
            if (shouldSkipModification(ship, upgrade, ctx.owns(owner), owner != null, ctx.isModule)) continue;
            upgrade.applyToFighters(ctx.member, ship, fighter, owner);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tooltip
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public String getDescriptionParam(int index, ShipAPI.HullSize hullSize, ShipAPI ship) {
        FleetMemberAPI fm = FleetMemberUtils.findMemberFromShip(ship);
        if (fm == null) return "SHIP NOT FOUND";
        if (fm.getShipName() == null) {
            return "SHIP MODULE";
        }
        return fm.getShipName();
    }

    @Override
    public void addPostDescriptionSection(TooltipMakerAPI hullmodTooltip, ShipAPI.HullSize hullSize, ShipAPI ship, float width, boolean isForModSpec) {
        FleetMemberAPI member = FleetMemberUtils.findMemberFromShip(ship);
        if (member == null) return;

        ShipModifications mods = ShipModLoader.get(member, ship.getVariant());
        if (mods == null) return;

        mods.populateTooltip(member, ship.getMutableStats(), hullmodTooltip, width, 500f, false, false, false);
    }
}
