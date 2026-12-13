package exoticatechnologies.modules

import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import exoticatechnologies.hullmods.ExoticaHullmodSync
import exoticatechnologies.hullmods.ExoticaTechHM
import exoticatechnologies.modifications.ShipModLoader
import exoticatechnologies.modifications.ShipModifications
import exoticatechnologies.modifications.VariantTagProvider
import exoticatechnologies.modifications.isActuallyEmpty
import exoticatechnologies.modifications.modules.ModuleLocation
import exoticatechnologies.modifications.modules.ShipModules
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Multi-module behaviour on an ED Shipyards Helltrain-shaped ship: five segment slots that all hold the same
 * variant id. Two identical Helltrains are in play so cross-ship leaks show up.
 */
class HelltrainModuleTests {
    private val roots = mutableListOf<Pair<FleetMemberAPI?, ShipVariantAPI>>()
    private val refit = TestRefitView()

    private lateinit var shipA: FleetMemberAPI
    private lateinit var shipB: FleetMemberAPI

    class TestRefitView : ShipModules.RefitView {
        override var rootMember: FleetMemberAPI? = null
        override var rootVariant: ShipVariantAPI? = null
        override var displayedMember: FleetMemberAPI? = null
        override var displayedVariant: ShipVariantAPI? = null
    }

    @Before
    fun setUp() {
        DefaultSettings.install()
        ShipModules.clear()
        VariantTagProvider.getInstance().clearCache()
        ShipModules.rootSource = ShipModules.RootSource { roots.toList() }
        ShipModules.refitView = refit

        shipA = FakeMember.create(Helltrain.fixedTree(), "ISS Alpha")
        shipB = FakeMember.create(Helltrain.fixedTree(), "ISS Bravo")
        addFleetMember(shipA)
        addFleetMember(shipB)
    }

    @After
    fun tearDown() {
        ShipModules.clear()
    }

    private fun addFleetMember(member: FleetMemberAPI) {
        roots.add(member to member.variant)
        // Every node carries bandwidth-only data, as ShipModFactory.generateForChildModules leaves it.
        for (node in ShipModules.nodesOf(member.variant)) ShipModLoader.set(member, node.variant, bandwidthOnly())
    }

    private fun bandwidthOnly() = ShipModifications().apply { bandwidth = 100f }

    private fun withUpgrade() = bandwidthOnly().apply { upgrades.putUpgrade("test_upgrade", 1) }

    private fun segment(member: FleetMemberAPI, slot: String): ShipVariantAPI =
        ShipModules.nodeAt(member.variant, listOf(slot))!!

    private fun hasUpgrade(variant: ShipVariantAPI) =
        VariantTagProvider.getInstance().getFromVariant(variant)?.hasUpgrades() == true

    private fun allNodes(root: ShipVariantAPI) = ShipModules.nodesOf(root).map { it.variant }

    @Test
    fun every_segment_is_its_own_node_even_with_identical_variant_ids() {
        val paths = Helltrain.SLOTS.map { slot -> ShipModules.locate(segment(shipA, slot)).path }
        assertEquals(Helltrain.SLOTS.map { listOf(it) }, paths)

        val located = ShipModules.locate(segment(shipB, "SEGMENT3"))
        assertSame(shipB, located.ship.rootMember)
        assertEquals(listOf("SEGMENT3"), located.path)
    }

    @Test
    fun writing_one_segment_touches_no_sibling_segment_and_no_twin_ship() {
        ShipModLoader.set(shipA, segment(shipA, "SEGMENT1"), withUpgrade())

        assertTrue(hasUpgrade(segment(shipA, "SEGMENT1")))
        for (slot in Helltrain.SLOTS - "SEGMENT1") assertFalse(slot, hasUpgrade(segment(shipA, slot)))
        assertFalse(hasUpgrade(shipA.variant))
        for (node in allNodes(shipB.variant)) assertFalse(hasUpgrade(node))
    }

    @Test
    fun whole_ship_mods_see_a_segment_that_is_not_walked_first() {
        // SEGMENT1 is walked last; the old (member id + hullVariantId) de-duplication only ever read the first segment.
        ShipModLoader.set(shipA, segment(shipA, "SEGMENT1"), withUpgrade())

        val wholeShip = ShipModLoader.getWholeShipMods(shipA, shipA.variant)
        assertEquals(6, wholeShip.size)
        assertFalse(wholeShip.isActuallyEmpty())
        assertTrue(ShipModLoader.getWholeShipMods(shipB, shipB.variant).isActuallyEmpty())
    }

    @Test
    fun a_ship_without_exotica_never_strips_the_hullmod_from_another_ship() {
        ShipModLoader.set(shipA, segment(shipA, "SEGMENT1"), withUpgrade())
        ExoticaHullmodSync.apply(ShipModules.shipOf(shipA.variant, shipA))
        // The refit screen is showing ship A (root and its working copy) while ship B is processed.
        val workingA = shipA.variant.clone()
        refit.rootMember = shipA
        refit.rootVariant = workingA
        refit.displayedMember = shipA
        refit.displayedVariant = workingA

        ExoticaHullmodSync.strip(ShipModules.shipOf(shipB.variant, shipB))
        ShipModules.locate(segment(shipB, "SEGMENT2"), shipB).let { ExoticaHullmodSync.strip(it.ship) }

        for (node in allNodes(shipA.variant) + allNodes(workingA)) {
            assertTrue("$node lost the hullmod", node.hasHullMod(ExoticaTechHM.HULLMOD_ID))
        }
    }

    @Test
    fun hullmod_goes_on_every_node_of_the_ship_that_owns_the_data_only() {
        ShipModLoader.set(shipA, segment(shipA, "SEGMENT4"), withUpgrade())
        ExoticaHullmodSync.apply(ShipModules.shipOf(segment(shipA, "SEGMENT4"), shipA))

        for (node in allNodes(shipA.variant)) assertTrue(node.hasHullMod(ExoticaTechHM.HULLMOD_ID))
        for (node in allNodes(shipB.variant)) assertFalse(node.hasHullMod(ExoticaTechHM.HULLMOD_ID))
    }

    @Test
    fun refit_module_tab_writes_reach_the_same_segment_in_every_copy_only() {
        // Refit on ship A: working copy of the tree, segment 3 selected. The tab's member holds the working
        // tree's segment instance; the display edits its own clone of it.
        val workingA = shipA.variant.clone()
        val workingSegment3 = ShipModules.nodeAt(workingA, listOf("SEGMENT3"))!!
        val moduleMember = FakeMember.create(workingSegment3, null)
        val displayClone = workingSegment3.clone()
        refit.rootMember = shipA
        refit.rootVariant = workingA
        refit.displayedMember = moduleMember
        refit.displayedVariant = displayClone

        ShipModLoader.set(moduleMember, displayClone, withUpgrade())

        assertTrue(hasUpgrade(displayClone))
        assertTrue(hasUpgrade(workingSegment3))
        assertTrue(hasUpgrade(segment(shipA, "SEGMENT3")))
        for (slot in Helltrain.SLOTS - "SEGMENT3") {
            assertFalse(slot, hasUpgrade(segment(shipA, slot)))
            assertFalse(slot, hasUpgrade(ShipModules.nodeAt(workingA, listOf(slot))!!))
        }
        for (node in allNodes(shipB.variant)) assertFalse(hasUpgrade(node))

        // The module member resolves to ship A's root, so whole-ship decisions are made for the right ship.
        val location = ShipModules.locate(displayClone, moduleMember)
        assertSame(shipA, location.ship.rootMember)
        assertEquals(listOf("SEGMENT3"), location.path)
    }

    @Test
    fun a_shared_stock_segment_is_never_written_and_writing_by_slot_clones_it_first() {
        val stock = Helltrain.sharedStockSegment()
        val shipC = FakeMember.create(Helltrain.unfixedTree(stock), "ISS Charlie")
        roots.add(shipC to shipC.variant)

        // All five slots of the unfixed ship hand back the one shared instance; it can't be placed or written.
        assertSame(stock, segment(shipC, "SEGMENT1"))
        assertSame(stock, segment(shipC, "SEGMENT5"))
        assertFalse(ShipModules.locate(stock, shipC).isModule)
        ShipModLoader.set(shipC, stock, withUpgrade())
        assertNull(VariantTagProvider.getInstance().getFromVariant(stock))

        // Writing through a slot path makes the tree private first, so each segment gets its own instance.
        val ship = ShipModules.makeWritable(ShipModules.shipOf(shipC.variant, shipC))
        val node = ShipModules.nodeAt(ship.rootVariant, listOf("SEGMENT2"))!!
        assertFalse(node.isStockVariant)
        ShipModLoader.set(shipC, node, withUpgrade())

        assertTrue(hasUpgrade(segment(shipC, "SEGMENT2")))
        assertFalse(hasUpgrade(segment(shipC, "SEGMENT1")))
        assertNull(VariantTagProvider.getInstance().getFromVariant(stock))
        assertTrue(stock.tags.isEmpty())
    }

    @Test
    fun removing_a_whole_ship_clears_every_segment_of_that_ship_only() {
        ShipModLoader.set(shipA, segment(shipA, "SEGMENT1"), withUpgrade())
        ShipModLoader.set(shipB, segment(shipB, "SEGMENT1"), withUpgrade())

        ShipModLoader.removeWholeShip(shipA)

        for (node in allNodes(shipA.variant)) assertNull(VariantTagProvider.getInstance().getFromVariant(node))
        assertTrue(hasUpgrade(segment(shipB, "SEGMENT1")))
    }

    @Test
    fun combat_module_member_resolves_to_the_root_member() {
        // Combat builds each module ship from rootMember.variant.getModuleVariant(slot) with a "temp" member.
        val tempMember = FakeMember.create(segment(shipB, "SEGMENT5"), "temp")
        val location: ModuleLocation = ShipModules.locate(tempMember.variant, tempMember)
        assertSame(shipB, location.ship.rootMember)
        assertTrue(location.isModule)
        assertNotNull(ShipModLoader.get(tempMember, tempMember.variant))
    }
}
