package exoticatechnologies.util

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.ShipAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.combat.WeaponAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.api.loading.VariantSource
import com.fs.starfarer.api.ui.UIComponentAPI
import com.fs.starfarer.api.ui.UIPanelAPI
import com.fs.starfarer.api.util.Misc
import exoticatechnologies.modifications.ShipModFactory
import exoticatechnologies.modifications.ShipModLoader
import exoticatechnologies.modifications.ShipModifications
import exoticatechnologies.modifications.exotics.Exotic
import exoticatechnologies.refit.checkRefitVariant
import exoticatechnologies.util.reflect.ReflectionUtils
import org.apache.log4j.Level
import org.apache.log4j.Logger
import org.lwjgl.util.vector.Vector
import org.lwjgl.util.vector.Vector2f
import java.awt.Color
import java.text.DecimalFormat
import kotlin.math.*

/**
 * Returns mods similar to [ShipModLoader.get] if they exist, or creates and initializes new random mods
 * and sets them on the member by using [ShipModFactory.generateForFleetMember]
 *
 * @return existing or new [ShipModifications]. Should never return new if something already exists for the
 * member,variant,mods triple. See snippet
 * ```
 *         var mods = ShipModLoader.get(member, member.variant)
 *         if (mods != null) {
 *             return mods
 *         }
 * ```
 *
 * If nothing exists, method will do this before returning
 * ```
 *     random.setSeed(member.id.hashCode().toLong())
 *     mods = ShipModifications()
 *     mods.bandwidth = generateBandwidth(member)
 *     ShipModLoader.set(member, member.variant, mods)
 * ```
 *
 *
 * @see ShipModFactory.generateForFleetMember
 */
fun FleetMemberAPI.getMods(): ShipModifications = ShipModFactory.generateForFleetMember(this)

fun ShipVariantAPI.fixModuleVariants() {
    this.stationModules.forEach { (slotId, _) ->
        val moduleVariant = this.getModuleVariant(slotId)
        val newModuleVariant = moduleVariant.getRefitVariant()
        if (newModuleVariant != moduleVariant) {
            this.setModuleVariant(slotId, newModuleVariant)
        }

        newModuleVariant.fixModuleVariants()
    }
}

fun ShipVariantAPI.getRefitVariant(): ShipVariantAPI {
    var shipVariant = this
    val originalShipVariantTags = shipVariant.tags
    if (shipVariant.isStockVariant || shipVariant.source != VariantSource.REFIT) {
        shipVariant = shipVariant.clone()
        shipVariant.originalVariant = null
        shipVariant.source = VariantSource.REFIT
        // if ship variant tags are empty and original ones are not, refresh them
        if (shipVariant.tags.isNullOrEmpty() && originalShipVariantTags.isNotEmpty()) {
            refreshShipVariantTags(shipVariant, originalShipVariantTags)
        }
    }
    return shipVariant
}

private fun refreshShipVariantTags(variant: ShipVariantAPI, originalTags: Collection<String>) {
    variant.clearTags()
    for (tag in originalTags) {
        variant.addTag(tag)
    }
}

/**
 * Single-abstract-method callback for [ShipVariantAPI.forEachModuleVariant].
 *
 * Declared as a `fun interface` rather than a plain `(ShipVariantAPI) -> Unit` so Java callers get
 * a native void-returning SAM (no `Unit.INSTANCE` boilerplate) while Kotlin callers still get
 * SAM-converted lambda syntax.
 *
 * Implementations MUST stay small, stateless, and short-lived: they may capture only local values
 * (accumulators, string ids), never `this`, member fields, or globals. Java's invokedynamic
 * hoists and caches stateless lambdas, so a capture-free implementation costs nothing after first
 * creation. The same instance is applied to every descendant of the walked tree.
 */
fun interface ModuleVariantAction {
    fun accept(variant: ShipVariantAPI)
}

/**
 * Pre-order walk of every station-module descendant of [this] variant (children before
 * grandchildren), invoking [action] once per descendant. The receiver itself is NOT visited.
 *
 * Cold-path traversal used by hullmod install/remove and whole-ship modification reads. It is
 * deliberately **non-inline**: the body recurses into itself, so inlining across the call sites
 * would only duplicate the loop body (plus the recursion forces the compiler to retain a separate
 * non-inline copy anyway) without removing any measurable call overhead on these cold paths.
 *
 * @param action the [ModuleVariantAction] to invoke once per descendant
 */
fun ShipVariantAPI.forEachModuleVariant(action: ModuleVariantAction) {
    for (slotId in stationModules.keys) {
        val childV = getModuleVariant(slotId) ?: continue
        action.accept(childV)
        childV.forEachModuleVariant(action)
    }
}

fun FleetMemberAPI.fixVariant() {
    val newVariant = this.variant.getRefitVariant()
    if (newVariant != this.variant) {
        this.setVariant(newVariant, false, false)
    }

    newVariant.fixModuleVariants()
}

fun UIPanelAPI.getChildrenCopy(): List<UIComponentAPI> {
    return ReflectionUtils.invoke("getChildrenCopy", this) as List<UIComponentAPI>
}

fun UIPanelAPI.getChildrenNonCopy(): List<UIComponentAPI> {
    return ReflectionUtils.invoke("getChildrenNonCopy", this) as List<UIComponentAPI>
}

fun UIComponentAPI.getParent(): UIPanelAPI {
    return ReflectionUtils.invoke("getParent", this) as UIPanelAPI
}

/**
 * Null-safely checks for equality, covering the case when either (or both) of the objects are null.
 */
fun Any?.safeEquals(other: Any?): Boolean {
    // Check if both objects are null
    if (this == null && other == null) {
        return true
    }
    // Check if one of the objects is null
    if (this == null || other == null) {
        return false
    }
    // Use the regular equals() method to compare non-null objects
    return this == other
}

// ShipAPI-related methods below

/**
 * Returns the [Vector2f] of where the ship is looking (facing) at
 * @return the ship's forward vector, similar to [com.fs.starfarer.api.util.Misc.getUnitVectorAtDegreeAngle] used with the ship's [ShipAPI.getFacing]
 */
fun ShipAPI.getForwardVector(): Vector2f {
    val rotationRadians = Math.toRadians(this.facing.toDouble())

    // Calculate the components of the forward vector
    val x = cos(rotationRadians).toFloat()
    val y = sin(rotationRadians).toFloat()

    // Return the forward vector
    return Vector2f(x, y)
}

/**
 * Returns the angle (in degrees) between this ship's Forward Vector and *anotherShip*
 *
 * @param anotherShip the other ship to which we should calculate our "turn delta"
 * @param useStrictMath whether to use strict math or fall back to [FastTrigUtils]. Defaults to **false**
 *
 * @return the difference in degrees, normalized in [0,360) range
 * @see [ShipAPI.getForwardVector]
 */
fun ShipAPI.getAngleDeltaToAnotherShip(anotherShip: ShipAPI, useStrictMath: Boolean = false): Float {
    // Since the previous implementation didn't work and unnecessarily involved forwardVector
    // lets try something simpler:
    // - calculate necessary facing from our ship to anotherShip
    // - calculate the difference in angles by subtracting necessary facing from our facing

    val targetDirectionAngle = this.location.getFacingTo(anotherShip.location, useStrictMath = useStrictMath)
    val differenceInAngles = this.facing - targetDirectionAngle

    return differenceInAngles
}

/**
 * Returns the absolute angle (in degrees) between this ship and *anotherShip*
 *
 * @param anotherShip the other ship to which we should calculate our "turn delta"
 * @param useStrictMath whether to use strict math or fall back to [FastTrigUtils]. Defaults to **false**
 *
 * @return the difference in degrees, as absolute value
 * @see [ShipAPI.getAngleDeltaToAnotherShip]
 */
fun ShipAPI.getAbsoluteAngleDeltaToAnotherShip(anotherShip: ShipAPI, useStrictMath: Boolean = false): Float {
    return this.getAngleDeltaToAnotherShip(anotherShip, useStrictMath = useStrictMath).absoluteValue
}

/**
 * Checks whether the ship has a hullmod installed on it (built-in or not)
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 */
fun ShipAPI.hasHullmod(hullModId: String): Boolean {
    return this.variant.hasHullMod(hullModId)
}

/**
 * Checks whether the ship has a hullmod built into it (or rather, whether the hullmod is installed as "built-in")
 *
 * NOTE: Should be used for checking hullmods that typically come with the ship from the start, for hullmods that the
 * player has built-in use [hasSModdedBuiltInHullmod]
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 */
fun ShipAPI.hasBuiltInHullmod(hullModId: String): Boolean {
    return this.variant.hullSpec.builtInMods.contains(hullModId)
}

/**
 * Checks whether the ship has a hullmod S-modded / built into it (or rather, whether the hullmod is installed as "built-in" in refit screen)
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 * @see Misc.getCurrSpecialModsList
 */
fun ShipAPI.hasSModdedBuiltInHullmod(hullModId: String): Boolean {
    return Misc.getCurrSpecialModsList(this.variant).map { hullmods -> hullmods.id }.containsIgnoreCase(hullModId)
}

/**
 * Returns distance from [this] ship to [otherShip]
 *
 * @param otherShip the other [ShipAPI] to calculate distance to
 * @return the distance between this ship and other ship
 */
fun ShipAPI.distanceToShip(otherShip: ShipAPI): Float {
    return (this.location.x - otherShip.location.x) * (this.location.x - otherShip.location.x) + (this.location.y - otherShip.location.y) * (this.location.y - otherShip.location.y)
}

/**
 * Returns whether [this] ship is moving away from [otherShip]
 *
 * **NOTE:** the method first calculates a vector of
 * ```kotlin
 *     toOtherShip = otherShip.location - this.location
 * ```
 * and then checks whether the dot-product of [otherShip]'s velocity with `toOtherShip` vector is positive.
 *
 * If it is **positive**, it is moving away from [this]; if it is **negative** it is moving towards [this]
 *
 * **BEWARE** that this method is **not symmetrical**, just because [this] is moving away from [otherShip] **does not**
 * mean that [otherShip] is also "moving away" from this, especially in the case of it tailing/chasing us
 *
 * @param otherShip the "other ship" we want to determine whether [this] ship is moving away from
 *
 * @return whether [this] ship is moving away from [otherShip]
 */
fun ShipAPI.isMovingAwayFromShip(otherShip: ShipAPI): Boolean {
    val toOtherShip = otherShip.location.sub(this.location)
    val dot = Vector2f.dot(otherShip.velocity, toOtherShip)
    return dot > 0f
}

/**
 * Calculates the facing [this] should have to "directly look at" [otherShip].
 *
 * @param otherShip the other ship we should calculate our facing to, to "directly look at" it
 * @param useStrictMath whether to use strict math or fall back to [FastTrigUtils]. Defaults to **false**
 *
 *
 * @see ShipAPI.getAngleDeltaToAnotherShip
 * @see Vector2f.getFacingTo
 */
fun ShipAPI.getFacingTo(otherShip: ShipAPI, useStrictMath: Boolean = false): Float {
    return this.location.getFacingTo(otherShip.location, useStrictMath = useStrictMath)
}

/**
 * Determines whether two ships are moving apart from each other.
 *
 * This method calculates the relative velocity of [shipB] with respect to [shipA]
 * and projects it onto the line connecting the two ships. If the projection is positive,
 * the distance between them is increasing (they are separating). If negative, the distance
 * is decreasing (they are closing in).
 *
 * **NOTE:** unlike [ShipAPI.isMovingAwayFromShip], this method **is symmetrical**,
 * since it answers a different question - "is the distance between these two ships increasing?"
 *
 * @param shipA the first ship
 * @param shipB the second ship
 * @return true if the ships are moving away from each other (distance increasing),
 *         false if they are moving closer together (distance decreasing or unchanged)
 */

fun areShipsSeparating(shipA: ShipAPI, shipB: ShipAPI): Boolean {
    val deltaPos = Vector2f.sub(shipB.location, shipA.location, null)
    val deltaVel = Vector2f.sub(shipB.velocity, shipA.velocity, null)
    return Vector2f.dot(deltaVel, deltaPos) > 0f
}

// FleetMemberAPI-related methods below

/**
 * Checks whether the ship has a hullmod installed on it (built-in or not)
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 */
fun FleetMemberAPI.hasHullmod(hullModId: String): Boolean {
    return this.variant.hasHullMod(hullModId)
}

/**
 * Checks whether the ship has a hullmod built into it (or rather, whether the hullmod is installed as "built-in")
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 */
fun FleetMemberAPI.hasBuiltInHullmod(hullModId: String): Boolean {
    return this.variant.hullSpec.builtInMods.contains(hullModId)
}

/**
 * Checks whether the ship has a hullmod S-modded / built into it (or rather, whether the hullmod is installed as "built-in" in refit screen)
 * @param hullModId the hull mod's ID to check for
 * @return whether the hullmod is installed
 * @see Misc.getCurrSpecialModsList
 */
fun FleetMemberAPI.hasSModdedBuiltInHullmod(hullModId: String): Boolean {
    return Misc.getCurrSpecialModsList(this.variant).map { hullmods -> hullmods.id }.containsIgnoreCase(hullModId)
}

/**
 * Method that plays a sound with a [soundId] ID, using the [ship]'s location and velocity,
 * with a [pitch] and [volume] pitch and volume
 */
fun playSound(soundId: String, ship: ShipAPI, pitch: Float = 1.0f, volume: Float = 1.0f) {
    Global.getSoundPlayer().playSound(
            soundId,
            pitch,
            volume,
            ship.location,
            ship.velocity
    )
}

/**
 * Returns names of all ships in a list
 *
 * @param shipList list of ships whose names to return
 * @return list of these ships' names
 */
fun getNamesOfShipsInListOfShips(shipList: List<ShipAPI>): List<String> {
    return shipList.map { ship -> ship.name }
}

/**
 * For simple ships, this is exactly the same as [ShipAPI.getAllWeapons] but for multi-segmented ships, it will
 * walk through all segments and return *all* weapons on the ship regardless of whether [ship] was the main module or not
 *
 * @param ship ship which to walk through and gather all weapons to be returned
 * @return all weapons contained in [ship], all of it's children or all of it's parent's children
 */
fun getAllShipWeapons(ship: ShipAPI): List<WeaponAPI> {
    return getAllShipSections(ship)
            .flatMap { shipModule -> shipModule.allWeapons }
}

/**
 * Data class for holding all necessary params to pass to [ShipAPI.addAfterimage]
 */
data class AfterimageData(
        /**
         * Color to use
         */
        val color: Color,
        /**
         * Location X, be aware that afterimages use ship-relative coordinates so anything other than 0 will
         * displace it from the ship
         */
        val locX: Float,
        /**
         * Location Y, be aware that afterimages use ship-relative coordinates so anything other than 0 will
         * displace it from the ship
         */
        val locY: Float,
        /**
         * Velocity X, velocity to apply to the afterimage
         */
        val velX: Float,
        /**
         * Velocity Y, velocity to apply to the afterimage
         */
        val velY: Float,
        /**
         * Maximum jitter to apply
         */
        val maxJitter: Float,
        /**
         * The "transitioning-in" duration
         */
        val inDuration: Float,
        /**
         * The afterimage duration
         */
        val duration: Float,
        /**
         * The "transitioning-out" duration
         */
        val outDuration: Float,
        /**
         * Whether this afterimage is additive
         */
        val additive: Boolean,
        /**
         * Whether the afterimage will combine with sprite color
         */
        val combineWithSpriteColor: Boolean,
        /**
         * Whether this afterimage is above or below the ship
         */
        val aboveShip: Boolean
)

/**
 * Adds an afterimage to [ship] by using data from [AfterimageData]
 *
 * @param ship to add the afterimage to
 * @param data afterimage arguments
 */
fun addAfterimageTo(ship: ShipAPI, data: AfterimageData) {
    ship.addAfterimage(
            data.color,
            data.locX,
            data.locY,
            data.velX,
            data.velY,
            data.maxJitter,
            data.inDuration,
            data.duration,
            data.outDuration,
            data.additive,
            data.combineWithSpriteColor,
            data.aboveShip
    )
}

/**
 * Applies an afterimage to all modules of [ship], while applying [data] to the [ShipAPI.addAfterimage]
 * Internally uses [getAllShipSections] and calls [addAfterimageTo] on each one of them
 *
 * @param ship the ship to which to apply the afterimage
 * @param data the [AfterimageData] to apply
 * @see getAllShipSections
 * @see addAfterimageTo
 */
fun addAfterimageToWholeShip(ship: ShipAPI, data: AfterimageData) {
    val sections = getAllShipSections(ship)
    for (section in sections) {
        addAfterimageTo(section, data)
    }
}

/**
 * Returns all modules of the ship the [ship] belongs to. For single-module ships, [ship] is already the whole ship.
 *
 * For multi-module ships, the method will gather all modules regardless of whether [ship] is the main module or
 * child module.
 *
 * @param ship the ship for which to collect all modules
 * @return list of [ship]'s ship modules, parent (root module) being last
 */
fun getAllShipSections(ship: ShipAPI): List<ShipAPI> {
    // If ship is parent, apply to children
    if (ship.childModulesCopy.isNotEmpty()) {
        return combineIntoList(ship.childModulesCopy, ship)
    }

    // If ship is a submodule, get parent, and apply to all his children
    if (ship.parentStation != null) {
        val parent = ship.parentStation
        return combineIntoList(parent.childModulesCopy, parent)
    }

    // The last scenario is - it's single module ship, so just return that
    return listOf(ship)
}

/**
 * Returns the root module of a ship.
 *
 * If this ship is a multimodule ship, the method will return the main module regardless of which module it's called on.
 * If this ship is not a multimodule ship, this method will just return [this], which also happens to be the root module.
 *
 * @return the root (main) module of this ship
 */
fun ShipAPI.getRootModule(): ShipAPI {
    // A bit of a hack but no point in reinventing the wheel now ...
    return getAllShipSections(this).last()
}

/**
 * Whether this module is the root module of the ship. Should always return true for single module ships.
 *
 * @return whether [this] is the root module of the whole ship
 */
fun ShipAPI.isRootModule(): Boolean {
    val rootModuleShip = this.getRootModule()
    return this.hullSpec.hullId == rootModuleShip.hullSpec.hullId
}

/**
 * Returns whether the [ship] is a multi-module (or belongs to a multi-module) ship.
 * Internally calls [getAllShipSections] so you might not want to call this in every frame
 *
 * @param ship the ship to check
 * @return [false] if it's a single-module or [true] if it's a multi-module ship
 * @see getAllShipSections
 * @see isMultiModuleShipFast
 */
fun isMultiModuleShip(ship: ShipAPI): Boolean {
    return getAllShipSections(ship).size > 1
}

/**
 * Faster version to check whether the [ship] is a multi-module (or belongs to a multi-module) ship.
 * Internally checks whether [ShipAPI.getParentStation] is non-null or [ShipAPI.getChildModulesCopy] is non-empty
 *
 * @param ship the ship to check
 * @return [false] if it's a single-module or [true] if it's a multi-module ship
 * @see isMultiModuleShip
 */
fun isMultiModuleShipFast(ship: ShipAPI): Boolean {
    return ship.parentStation != null || ship.childModulesCopy.isNotEmpty()
}

/**
 * Returns whether this ship is a multi-module (or belongs to a multi-module) ship.
 * Internally calls [getAllShipSections] so you might not want to call this in every frame
 *
 * @return whether [false] if it's a single-module or [true] if it's a multi-module ship
 * @see getAllShipSections
 * @see isMultiModuleShip
 * @see isMultiModuleShipFast
 */
fun ShipAPI.isThisAMultiModuleShip(): Boolean {
    return getAllShipSections(this).size > 1
}

/**
 * Faster version to check whether this ship is a multi-module (or belongs to a multi-module) ship.
 * Internally checks whether [ShipAPI.getParentStation] is non-null or [ShipAPI.getChildModulesCopy] is non-empty
 *
 * @return whether [false] if it's a single-module or [true] if it's a multi-module ship
 * @see ShipAPI.isThisAMultiModuleShip
 */
fun ShipAPI.isThisAMultiModuleShipFast(): Boolean {
    return this.parentStation != null || this.childModulesCopy.isNotEmpty()
}

/**
 * Returns whether this ship is a multi-module ship - or rather, whether this [FleetMemberAPI] has children.
 * Internally calls [getChildModuleVariantList] so you might not want to call this in every frame
 *
 * @param ship the ship to check
 * @return [false] if it's a single-module or [true] if it's a multi-module ship
 */
fun FleetMemberAPI.isMultiModuleShip(): Boolean {
    return getChildModuleVariantList(this).isNotEmpty()
}

/**
 * Method for calculating a vector pointing from [fromVector] to [toVector]
 *
 * @param fromVector the vector from which we want to start pointing
 * @param toVector the vector to which we want to point to
 * @param isNormalized whether the resulting vector should be normalized or not. Defaults to [false]
 * @return vector pointing from [fromVector] to [toVector], which is normalized or not depending on [isNormalized]
 */
fun getDirectionVector(fromVector: Vector2f, toVector: Vector2f, isNormalized: Boolean = false): Vector2f {
    val directionVector = toVector.sub(fromVector)
    return if(isNormalized) {
        directionVector.normalized()
    } else {
        directionVector
    }
}


/**
 * Returns vector pointing from this vector to [toVector]
 *
 * @param toVector the vector to point to
 * @return vector pointing from this vector to [toVector]
 */
fun Vector2f.getDirectionVectorTo(toVector: Vector2f): Vector2f {
    return toVector.sub(this)
}

/**
 * Calculates velocity vector, a vector which will allow us to get from
 * [fromVector] to [toVector] in [time] amount of time.
 *
 * @param fromVector first vector, from which we're starting to travel
 * @param toVector second vector, to which we are going to travel
 * @param time amount of time in which we want to get from [fromVector] to [toVector]
 * @return the velocity vector
 */
fun getVelocityVector(fromVector: Vector2f, toVector: Vector2f, time: Float): Vector2f {
    return toVector.sub(fromVector).div(time)
}

/**
 * Calculates the cross-product of two vectors [first] and [second]
 *
 * @param first the first vector
 * @param second the second vector
 * @return the cross-product of two vectors
 */
fun getCrossProduct(first: Vector2f, second: Vector2f): Float {
    return (first.x * second.y - first.y * second.x)
}

/**
 * Scalar division of [this] vector by [scalar]
 *
 * @param scalar the scalar to divide this vector with
 * @return vector that has it's X and Y divided by [scalar]
 */
fun Vector2f.div(scalar: Float): Vector2f {
    return Vector2f(this.x / scalar, this.y / scalar)
}

/**
 * Scalar multiplication of [this] vector by [scalar]
 *
 * @param scalar the scalar to multiply this vector with
 * @return vector that has it's X and Y multiplied by [scalar]
 */
fun Vector2f.mul(scalar: Float): Vector2f {
    return Vector2f(this.x * scalar, this.y * scalar)
}

/**
 * Scalar addition of [this] vector and [scalar]
 *
 * @param scalar the scalar to add to this vector
 * @return vector that has it's X and Y increased by [scalar]
 */
fun Vector2f.add(scalar: Float): Vector2f {
    return Vector2f(this.x + scalar, this.y + scalar)
}

/**
 * Scalar subtraction of [this] vector and [scalar]
 *
 * @param scalar the scalar to substract from this vector
 * @return vector that has it's X and Y subtracted by [scalar]
 */
fun Vector2f.sub(scalar: Float): Vector2f {
    return Vector2f(this.x - scalar, this.y - scalar)
}

/**
 * Vector division of [this] vector by [vector]
 *
 * @param vector the vector to divide this vector with
 * @return vector that has it's X and Y divided by [vector]'s X and Y
 */
fun Vector2f.div(vector: Vector2f): Vector2f {
    return Vector2f(this.x / vector.x, this.y / vector.y)
}

/**
 * Vector multiplication of [this] vector by [vector]
 *
 * @param vector the vector to multiply this vector with
 * @return vector that has it's X and Y multiplied by [vector]'s X and Y
 */
fun Vector2f.mul(vector: Vector2f): Vector2f {
    return Vector2f(this.x * vector.x, this.y * vector.y)
}

/**
 * Vector addition of [this] vector and [vector]
 *
 * @param vector the vector to add to this vector
 * @return vector that has it's X and Y increased by [vector]'s X and Y
 */
fun Vector2f.add(vector: Vector2f): Vector2f {
    return Vector2f(this.x + vector.x, this.y + vector.y)
}

/**
 * Vector subtraction of [this] vector and [vector]
 *
 * @param vector the vector to subtract from this vector
 * @return vector that has it's X and Y subtracted by [vector]'s X and Y
 */
fun Vector2f.sub(vector: Vector2f): Vector2f {
    return Vector2f(this.x - vector.x, this.y - vector.y)
}

/**
 * Calculate the magnitude (length) of this vector
 *
 * @see [Vector2f.length]
 */
fun Vector2f.magnitude(): Float {
    return sqrt(this.x * this.x + this.y * this.y)
}

/**
 * Normalize a vector, but unlike [Vector.normalise] this one doesn't throw for zero-length vectors
 *
 * @see [Vector.normalise]
 */
fun Vector2f.normalized(): Vector2f {
    val magnitude = this.magnitude()
    return if(magnitude != 0.0f) {
        Vector2f(x / magnitude, y / magnitude)
    } else {
        this
    }
}

/**
 * Returns a clone of [this] vector as a new instance
 */
fun Vector2f.clone(): Vector2f {
    return Vector2f(this.x, this.y)
}

/**
 * Rotates this vector around the origin by [angle] degrees.
 *
 * @param angle rotation angle in degrees
 * @return a new [Vector2f] rotated by the given angle
 */
fun Vector2f.rotate(angle: Float, useFastTrig: Boolean = true): Vector2f {
    if (angle == 0f) return this.clone()

    val angleRadians = Math.toRadians(angle.toDouble())
    val cosine = if(useFastTrig) { FastTrigUtils.cos(angleRadians)} else { cos(angleRadians) }
    val sine = if (useFastTrig) { FastTrigUtils.sin(angleRadians) } else { sin(angleRadians) }

    val xPrim = (this.x.toDouble() * cosine) - (this.y.toDouble() * sine)
    val yPrim = (this.x.toDouble() * sine) + (this.y.toDouble() * cosine)
    return Vector2f(
        xPrim.toFloat(),
        yPrim.toFloat()
    )
}

/**
 * Rotates this vector around a given [pivotPoint] by [angle] degrees.
 *
 * @param pivotPoint the point to rotate around
 * @param angle rotation angle in degrees
 * @return a new [Vector2f] rotated around the pivot
 */
fun Vector2f.rotateAroundPivot(pivotPoint: Vector2f, angle: Float, useFastTrig: Boolean = true): Vector2f {
    if (angle == 0f) return this.clone()

    // translate relative to pivot
    val temp = this.sub(pivotPoint)
    // rotate around origin
    val rotated = temp.rotate(angle, useFastTrig = useFastTrig)
    // translate back
    return rotated.add(pivotPoint)
}

/**
 * Replacement for [Misc.getDistance] which can work in tests.
 *
 * Calculates distance between [this] vector and [otherVector]
 *
 * @param otherVector the other vector to calculate distance to
 * @return the distance between [this] and [otherVector]
 */
fun Vector2f.distanceTo(otherVector: Vector2f): Float {
    return sqrt((this.x - otherVector.x) * (this.x - otherVector.x) + (this.y - otherVector.y) * (this.y - otherVector.y)).toFloat()
}

/**
 * Replacement for [Misc.getDistanceSq] which can work in tests.
 *
 * Calculates squared distance between [this] vector and [otherVector]
 *
 * @param otherVector the other vector to calculate distance to
 * @return the squared distance between [this] and [otherVector]
 */
fun Vector2f.distanceSquaredTo(otherVector: Vector2f): Float {
    return (this.x - otherVector.x) * (this.x - otherVector.x) + (this.y - otherVector.y) * (this.y - otherVector.y)
}

/**
 * Calculates the cross-product of [this] vector and [otherVector]
 *
 * @param otherVector the other vector
 * @return the cross product of [this] and [otherVector]
 */
fun Vector2f.crossProduct(otherVector: Vector2f): Float {
    return (this.x * otherVector.y - this.y * otherVector.x)
}

/**
 * Calculates the facing of [this] vector
 *
 * @return the normalized 'facing' of this vector in a [0,360) range
 */
fun Vector2f.getFacing(useFastTrig: Boolean = true): Float {
    // Do atan2 to obtain the radians
    val facingRadians = if (useFastTrig) { FastTrigUtils.atan2(this.y, this.x) } else { atan2(this.y.toDouble(), this.x.toDouble()) }
    // Convert to degrees
    val facingDegrees = Math.toDegrees(facingRadians)
    // Normalize to [0, 360] range
    val actualFacing = (facingDegrees + 360f) % 360f

    return actualFacing.toFloat()
}

/**
 * Calculates the facing of [this] to 'directly look at' [otherVector]
 *
 * @param otherVector the other vector, to get facing to
 * @return the facing for [this] to 'directly look at' [otherVector], in degrees, normalized in [0,360) range
 *
 * @see getFacing
 */
fun Vector2f.getFacingTo(otherVector: Vector2f, useStrictMath: Boolean = false): Float {
    return this.getDirectionVectorTo(otherVector).getFacing(useFastTrig = useStrictMath.not())
}

/**
 * Calculates the facing from [sourceVector] to [destinationVector] so that it is position to 'directly look at'
 *
 * @param sourceVector the source vector used to calculate facing from
 * @param destinationVector the vector used to calculate facing to
 *
 * @return the facing required for [sourceVector] to 'directly look at' [destinationVector], in degrees, normalized in [0,360) range
 */
fun calculateFacingTo(sourceVector: Vector2f, destinationVector: Vector2f): Float {
    return sourceVector.getFacingTo(destinationVector)
}

/**
 * Calculates velocity vector which will take us from [fromVector] to [toVector] in [time] amount of time,
 * while taking distance into account.
 *
 * Unlike [getVelocityVector], this method takes speed into account, which makes the distance between the vectors
 * matter more
 *
 * @param fromVector first vector, from which we're starting to travel
 * @param toVector second vector, to which we are going to travel
 * @param time amount of time in which we want to get from [fromVector] to [toVector]
 * @return the velocity vector
 *
 * @see getVelocityVector
 */
@Deprecated(
    message = "This method should not be used since it returns the same results as the other, faster method",
    replaceWith = ReplaceWith("getVelocityVector(fromVector: Vector2f, toVector: Vector2f, time: Float)"),
    level = DeprecationLevel.WARNING
)
fun calculateVelocityVector(fromVector: Vector2f, toVector: Vector2f, time: Float): Vector2f {
    val direction = getDirectionVector(fromVector, toVector)
    val distance = fromVector.distanceTo(toVector)
    val speed = distance / time

    return direction.mul(speed / distance)
}

/**
 * Method that combines [lists] into a single List
 *
 * Lists **have** to be of same type
 *
 * @param list the list to combine into the resulting list
 * @return list containing all listed elements (arguments)
 */
fun <T> combineIntoList(vararg lists: List<T>): List<T> {
    val retVal = mutableListOf<T>()
    for (list in lists) {
        retVal.addAll(list)
    }

    return retVal.toList()
}

/**
 * Method that combines a [list] and [elements] into a single List
 * List and elements **have** to be of same type
 *
 * @param list the list to combine into the resulting list
 * @param elements the elements to add onto that list
 * @return list containing all listed elements (arguments)
 */
fun <T> combineIntoList(list: List<T>, vararg elements: T): List<T> {
    val retVal = mutableListOf<T>()
    retVal.addAll(list)
    // I can't "pass" the vararg modifier to listOf() so calling it on 'elements' will just make a list of one array item
    for (element in elements) {
        retVal.add(element)
    }

    return retVal.toList()
}

/**
 * "Formats" the float [value] to [numDigits] significant decimals
 * Formatting is done by taking [10] to the *numDigits* power, multiplying the *value*, rounding it, then dividing
 * by the same power of 10, thus producing a float that's rounded to the wanted number of significant decimals
 *
 *      val float = 1.2345f
 *      println(float, 2)           // Output: 1.23
 *
 * @param value the float value to format
 * @param numDigits number of significant decimals to keep
 * @return a float that has **numDigits** significant decimals and rest set to 0
 * @see formatFloatAsString
 */
fun formatFloat(value: Float, numDigits: Int): Float {
    val powForFormatting = 10f.pow(numDigits)
    return Math.round(value * powForFormatting) / powForFormatting
}

/**
 * Formats the [float] [value] to [numDigits] significant decimals and returns the result as a [String]
 *
 *      val float = 1.501234
 *      println(formatFloatAsString(float, 2))         // Output: 12.50
 *
 * Unlike [formatFloat] this one uses a [DecimalFormat] internally
 *
 * @param value the float value to format
 * @param numDigits the wanted number of significant decimals to print
 * @return [value] formatted to [numDigits] number of decimals, as String
 * @see formatFloat
 */
fun formatFloatAsString(value: Float, numDigits: Int): String {
    val sb = StringBuilder()
    sb.append("#.")
    for (index in 0 until numDigits) {
        sb.append("0")
    }

    val formatter = DecimalFormat(sb.toString())
    return formatter.format(value)
}

/**
 * Method that iterates through the [list][this] and searches for [string] while ignoring case.
 * If such an element is found, it returns **true**, otherwise returns **false**. Also returns **false** if [string] is null
 *
 * @param list the list to search for
 * @param string the string to look for
 * @return whether the **string** was found in this list or not while ignoring case
 */
fun List<String>.containsIgnoreCase(string: String?): Boolean {
    if (string == null) return false

    for (item in this) {
        if (item.contentEquals(string, true)) return true
    }

    return false
}

/**
 * Method that returns a sorted list of all child module variants belonging to the passed-in [fleetMemberAPI]
 *
 * **NOTE:** Does **not** include the root module's variant in the list.
 *
 * @param fleetMemberAPI the [FleetMemberAPI] to look up child module variants for
 * @return a list containing [ShipVariantAPI] variants belonging to child modules, or empty list
 * if [fleetMemberAPI]'s variant's moduleSlots are empty or [fleetMemberAPI] does not belong to the root module of the ship
 */
fun getChildModuleVariantList(fleetMemberAPI: FleetMemberAPI): List<ShipVariantAPI> {
    val retVal = mutableListOf<ShipVariantAPI>()
    if (fleetMemberAPI.variant.moduleSlots == null || fleetMemberAPI.variant.moduleSlots.isEmpty()) return emptyList()
    val moduleSlotList = fleetMemberAPI.variant.moduleSlots.asSortedStringList()
    for (slot in moduleSlotList) {
        val moduleVariant = fleetMemberAPI.variant.getModuleVariant(slot)
        retVal.add(moduleVariant)
    }
    return retVal.toList()
}

/**
 * Method that returns a sorted list of all child module variants belonging to the passed-in [fleetMemberAPI] along with
 * the root module's ([fleetMemberAPI]'s) variant. The main module's variant will be last in the list.
 *
 * **NOTE:** **MUST** be called from the root module
 *
 * @param fleetMemberAPI the [FleetMemberAPI] to look up module variants for
 * @return a list containing [ShipVariantAPI] variants belonging to all modules
 */
fun getAllModulesVariantList(fleetMemberAPI: FleetMemberAPI): List<ShipVariantAPI> {
    val retVal = mutableListOf<ShipVariantAPI>()
    // Add all child modules first
    retVal.addAll(getChildModuleVariantList(fleetMemberAPI))
    // And add own module variant last
    retVal.add(fleetMemberAPI.variant)

    return retVal.toList()
}

/**
 * Method used to plug a certain hole in the logic and timing of things mostly concerning [HullmodExotic]s;
 * Namely, [InstallMethod] will write an [Exotic] directly into the installing member; [HullmodExotic.onInstall]
 * then propagates it to the other modules of the ship.
 *
 * **HOWEVER** if the installing module already had some exotics, and installing e.g. AlphaSubcore brings it to MAX,
 * then the just-installed hullmod exotic won't actually be applied to the installing module due to not being
 * under the max exotic limit.
 *
 * This method checks whether [this] is under exotic limit, and then checks if [this] already contains [exotic] in the case
 * it's not under limit.
 *
 * @return whether [this] is under limit or already contains this exotic
 *
 * @see [Exotic.isUnderExoticLimit]
 * @see [Exotic.hasExotic]
 */
fun ShipModifications.shouldAllowInstallation(member: FleetMemberAPI, exotic: Exotic): Boolean {
    val underExoticLimit = this.isUnderExoticLimit(member)
    // If we're not under exotic limit due to InstallMethod's direct write, check if we have it
    return if (underExoticLimit) {
        // If we're under limit, then we should most certainly proceed
        true
    } else {
        // If we're at limit, due to InstallMethod's direct write; if that module actually
        // had an exotic, and then the InstallMethod pre-wrote a HullmodExotic, with default
        // settings, that module will have already reached 2, so it would not be considered
        // under the limit; however, if it gets skipped then everything will fall apart
        // well - break is more like it, because the installing module will actually NOT get
        // the HullmodExotic's hullmod applied to it; in the case of e.g. AlphaSubcore - it's OP
        // will not have been reduced. Which is why we must let it through, even if it's already installed.

        val alreadyHasExotic = this.hasExotic(exotic)

        // And return if we should proceed
        alreadyHasExotic
    }
}

/**
 * Returns a sorted list of List<String>
 */
fun List<String>.asSortedStringList(): List<String> {
    val temp = this.toMutableList()
    temp.sort()
    return temp.toList()
}

/**
 * Returns a progression from this value down to
 * but not including the specified [to] value.
 *
 * Technically, like [until], just downwards
 */
infix fun Int.downUntil(to: Int): IntProgression {
    // If 'to' is the highest possible value,
    // nothing can be 'greater than' it to stop at.
    if (to >= Int.MAX_VALUE) return IntRange.EMPTY

    // Equivalent to: i = start; i > to; i--
    // Which is: i = start; i >= (to + 1); i--
    return this downTo (to + 1)
}

/**
 * Method that checks whether we're currently located in the Refit screen or not.
 */
fun runningFromRefitScreen(): Boolean {
    return StarsectorAPIInteractor.runningFromRefitScreen()
}

/**
 * Method that checks whether we're currently located in the "Exotica Technologies" screen or not.
 */
fun runningFromExoticaTechnologiesScreen(): Boolean {
    return StarsectorAPIInteractor.runningFromExoticaTechnologiesScreen()
}

val <T> T.exhaustive: T
    get() = this

fun <T, V> pairOf(first: T, second: V): Pair<T, V> {
    return Pair(first, second)
}

fun log(logMsg: String, logger: Logger, logLevel: Level = Level.DEBUG) {
    with(logger) {
        when (logLevel) {
            Level.DEBUG -> this.debug(logMsg)
            Level.INFO -> this.info(logMsg)
            Level.WARN -> this.warn(logMsg)
            Level.ERROR -> this.error(logMsg)
            Level.FATAL -> this.fatal(logMsg)

            else -> { /* do nothing */ }
        }.exhaustive
    }
}

fun shouldLog(logMsg: String, logger: Logger, logLevel: Level, minLogLevel: Level = Level.ALL) {
    // We won't log any logLevels below the minimum one
    if (logLevel.isGreaterOrEqual(minLogLevel).not()) return;
    log(
            logMsg = logMsg,
            logger = logger,
            logLevel = logLevel
    )
}

object AnonymousLogger {
    private val logger: Logger = Logger.getLogger(AnonymousLogger::class.java)

    fun log(log: String, logLevel: Level = Level.INFO) {
        log(log, "AnonymousLogger", logLevel)
    }

    fun log(log: String, logtag: String, logLevel: Level = Level.INFO) {
        log("[$logtag] $log", logger, logLevel)
    }
}
