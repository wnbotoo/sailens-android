package com.sailens.guidance.processor.decision

import com.sailens.guidance.config.AnalysisConfig
import com.sailens.guidance.config.DetFirstConfig
import com.sailens.guidance.config.MetricGateConfig
import com.sailens.guidance.depth.ContactValidity
import com.sailens.guidance.geometry.HeightSource
import com.sailens.guidance.model.analysis.FrameQuality
import com.sailens.guidance.model.analysis.GroundTypeChange
import com.sailens.guidance.model.analysis.RoadSafetyState
import com.sailens.guidance.model.analysis.SceneSnapshot
import com.sailens.guidance.model.analysis.VisionFaults
import com.sailens.guidance.model.common.DirectionZone
import com.sailens.guidance.model.common.DistanceLevel
import com.sailens.guidance.model.common.EventCategory
import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.common.GroundType
import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.model.common.Severity
import com.sailens.guidance.model.common.UrgencyLevel
import com.sailens.guidance.model.scene.Admission
import com.sailens.guidance.model.scene.EventComponent
import com.sailens.guidance.model.scene.HazardRef
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.guidance.model.scene.SceneEventMessageKeys
import com.sailens.guidance.model.perception.DetectedObstacle
import com.sailens.guidance.model.perception.ObstacleSource
import com.sailens.guidance.safety.GuidanceQualifier
import com.sailens.guidance.safety.pausesPathPrompts
import com.sailens.guidance.safety.visionFaults

/**
 * 事件生成器
 */
class EventGenerator(
    /** Internal so that the qualification is derived from the config this generator decides with. */
    internal val config: AnalysisConfig = AnalysisConfig(),
) {
    private companion object {
        private const val MIN_HARD_BLOCKED_CONFIDENCE = 0.75f
        private const val MAX_HARD_BLOCKED_VERTICAL_REACH = 0.55f
        private const val MAX_HARD_BLOCKED_FLOOD_REACH = 0.12f
        private const val MAX_HARD_BLOCKED_WIDTH_RETENTION = 0.35f
        private const val MIN_OBSTACLE_CONFIDENCE_TO_ANNOUNCE = 0.55f
        private const val MIN_PERSON_CENTER_AREA_RATIO = 0.012f
        private const val MIN_BICYCLE_CENTER_AREA_RATIO = 0.012f
        private const val MIN_VEHICLE_CENTER_AREA_RATIO = 0.016f
        private const val MIN_STATIC_CENTER_AREA_RATIO = 0.030f
        private const val MIN_ROADSIDE_STATIC_CENTER_AREA_RATIO = 0.050f
        private const val MIN_PERSON_SIDE_AREA_RATIO = 0.016f
        private const val MIN_SIDE_OBSTACLE_AREA_RATIO = 0.035f
        private const val MIN_ROADSIDE_STATIC_SIDE_AREA_RATIO = 0.060f
        private const val MIN_PERSON_CENTER_BOTTOM_Y = 0.56f
        private const val MIN_DYNAMIC_CENTER_BOTTOM_Y = 0.55f
        private const val MIN_STATIC_CENTER_BOTTOM_Y = 0.65f
        private const val MIN_ROADSIDE_STATIC_BOTTOM_Y = 0.72f
        private const val MIN_PERSON_SIDE_BOTTOM_Y = 0.54f
        private const val MIN_SIDE_OBSTACLE_BOTTOM_Y = 0.65f
        private val ROADSIDE_STATIC_CLASS_NAMES = setOf(
            "potted_plant",
            "stop_sign",
            "bench",
            "chair",
        )
    }

    /** The policy switches this generator's config carries. */
    val detFirst: DetFirstConfig get() = config.detFirst

    /**
     * The states [generate] makes the SENSOR_QUALITY and GROUND_UNRECOGNIZED events for: the projection of the same
     * qualification it decides with, so what the shell alerts on and what Guidance generates events for are one thing.
     */
    fun visionFaults(snapshot: SceneSnapshot): VisionFaults = GuidanceQualifier.baseline(snapshot, config).visionFaults()

    fun generate(snapshot: SceneSnapshot, now: Long): List<SceneEvent> {
        val events = mutableListOf<SceneEvent>()
        // Whether this frame lets Guidance judge the way ahead: read from the snapshot itself, by the test the trace,
        // the capture and the shell's safety state carry.
        val baseline = GuidanceQualifier.baseline(snapshot, config)
        val faults = baseline.visionFaults()

        // 0. 输入质量。镜头被挡/环境过暗时，下面所有基于画面的判断都不可信，
        //    但这条事件仍然照常生成——由 EventConflictResolver 负责让它压掉其余全部事件。
        if (faults.frameQuality != FrameQuality.OK) {
            events.add(createSensorQualityEvent(faults.frameQuality, now))
        }

        // 1. 连通性事件的前提是底部是模型认得的地面。**确认**认不出后（持续一段时间，而不是一帧），
        //    它们只是在复述"模型不认识这种地面"（室内地板被判成 building → 一直"前方不通"），暂停；
        //    同时播一条状态提示，说清楚"无法判断前方能否通行"，而不是让用户把"没提示"当成"能走"。
        //    确认之前一律照常播：sem 分不清不认识的地板和贴脸的墙，见 GroundRecognitionAnalyzer。
        //    障碍物检测不依赖地面，始终照常。
        val pathJudgementReliable = !baseline.pausesPathPrompts
        if (faults.groundUnrecognized) {
            events.add(createGroundUnrecognizedEvent(now))
        }

        // 2. 阻塞 / 复杂路况事件
        if (pathJudgementReliable && snapshot.connectivity.isBlocked) {
            if (isHardBlocked(snapshot)) {
                events.add(createBlockedEvent(snapshot, now))
            } else if (!config.detFirst.pathComplexOff) {
                events.add(createPathComplexEvent(snapshot, now))
            }
        }

        // 3. 收窄事件
        if (pathJudgementReliable &&
            config.enableNarrowingEvents &&
            snapshot.connectivity.isNarrowing &&
            !snapshot.connectivity.isBlocked
        ) {
            events.add(createNarrowingEvent(snapshot, now))
        }

        // 4.  障碍物事件
        val obstacleGroups = announcedObstacleGroups(snapshot.obstacles)
        if (obstacleGroups.isNotEmpty()) {
            events.addAll(createObstacleEvents(obstacleGroups, now))
        }

        // 5. 路口事件
        val emitsIntersection = config.enableIntersectionEvents && snapshot.sceneElements.hasIntersection
        if (emitsIntersection) {
            events.add(createIntersectionEvent(now))
        } else if (config.enableTrafficLightEvents && snapshot.sceneElements.hasTrafficLight) {
            events.add(createTrafficLightEvent(now))
        }

        // 6. 道路安全事件默认不播，避免把不稳定的车道/机动车道识别当作确定提示。
        if (config.enableRoadWarningEvents && snapshot.roadSafety.isDangerous) {
            events.add(createRoadWarningEvent(snapshot.roadSafety, now))
        }

        // 7. 地面变化事件默认不播，当前只作为分析/debug 信号保留。
        if (config.enableGroundChangeEvents) {
            snapshot.groundTypeChange?.let {
                events.add(createGroundChangeEvent(it, now))
            }
        }

        // suggestedBias 目前只是各扫描层最宽通行片段的质心偏移，不证明该侧片段与用户脚下
        // 属于同一个前向连通分量。因此它只能保留为诊断信号，不能生成"靠左/靠右"这类
        // 可执行指令。恢复方向后缀前，分析层必须提供左右候选路线各自的连通性与安全性证据。
        return events
    }

    private fun createSensorQualityEvent(quality: FrameQuality, now: Long): SceneEvent {
        val messageKey = when (quality) {
            FrameQuality.OBSTRUCTED -> SceneEventMessageKeys.CAMERA_BLOCKED
            FrameQuality.TOO_DARK -> SceneEventMessageKeys.LOW_LIGHT
            FrameQuality.OK -> error("createSensorQualityEvent called with FrameQuality.OK")
        }

        return SceneEvent(
            timestamp = now,
            category = EventCategory.SENSOR_QUALITY,
            // 遮挡是 CRITICAL：用户正举着一个瞎掉的手机在走路，这比任何前方障碍都紧急，
            // 且需要打断当前播报队列。过暗只是可靠性下降，HIGH 足够。
            priority = if (quality == FrameQuality.OBSTRUCTED) {
                EventPriority.CRITICAL
            } else {
                EventPriority.HIGH
            },
            messageKey = messageKey,
            expiresAt = now + 6000,
            dedupeKey = "sensor_quality_${quality.name.lowercase()}",
            severity = Severity.SEVERE,
        )
    }

    private fun createGroundUnrecognizedEvent(now: Long): SceneEvent {
        return SceneEvent(
            timestamp = now,
            category = EventCategory.GROUND_UNRECOGNIZED,
            // 状态说明，不是眼前的危险：任何障碍物提示都该排在它前面，它也不该打断场景描述。
            priority = EventPriority.LOW,
            messageKey = SceneEventMessageKeys.GROUND_UNRECOGNIZED,
            expiresAt = now + 5000,
            dedupeKey = "ground_unrecognized",
            severity = Severity.MODERATE,
        )
    }

    private fun createBlockedEvent(snapshot: SceneSnapshot, now: Long): SceneEvent {
        val priority = when (snapshot.connectivity.blockageSeverity) {
            Severity.SEVERE -> EventPriority.CRITICAL
            Severity.MODERATE -> EventPriority.HIGH
            else -> EventPriority.MEDIUM
        }

        return SceneEvent(
            timestamp = now,
            category = EventCategory.BLOCKED,
            priority = priority,
            messageKey = SceneEventMessageKeys.BLOCKED,
            expiresAt = now + 5000,
            dedupeKey = "blocked",
            confidence = snapshot.connectivity.blockageConfidence,
            severity = snapshot.connectivity.blockageSeverity
        )
    }

    private fun isHardBlocked(snapshot: SceneSnapshot): Boolean {
        val connectivity = snapshot.connectivity
        if (connectivity.blockageSeverity != Severity.SEVERE) return false
        if (connectivity.blockageConfidence < MIN_HARD_BLOCKED_CONFIDENCE) return false
        return connectivity.verticalReachRatio <= MAX_HARD_BLOCKED_VERTICAL_REACH &&
            connectivity.floodReachRatio <= MAX_HARD_BLOCKED_FLOOD_REACH &&
            connectivity.widthRetentionP25 <= MAX_HARD_BLOCKED_WIDTH_RETENTION
    }

    private fun createPathComplexEvent(snapshot: SceneSnapshot, now: Long): SceneEvent {
        return SceneEvent(
            timestamp = now,
            category = EventCategory.PATH_COMPLEX,
            priority = EventPriority.MEDIUM,
            messageKey = SceneEventMessageKeys.PATH_COMPLEX,
            expiresAt = now + 5000,
            dedupeKey = "path_complex",
            confidence = snapshot.connectivity.blockageConfidence,
            severity = snapshot.connectivity.blockageSeverity
        )
    }

    private fun shouldAnnounceObstacle(obstacle: DetectedObstacle): Boolean {
        if (!obstacle.isStable(minFrames = 3)) return false
        if (obstacle.confidence < MIN_OBSTACLE_CONFIDENCE_TO_ANNOUNCE) return false
        if (obstacle.distance == DistanceLevel.FAR && obstacle.urgency < UrgencyLevel.CRITICAL) return false

        return when (obstacle.zone) {
            DirectionZone.CENTER -> {
                if (!isCloseEnoughForCenterAnnouncement(obstacle)) return false
                obstacle.urgency >= UrgencyLevel.CRITICAL ||
                    obstacle.distance == DistanceLevel.NEAR ||
                    obstacle.areaRatio >= centerAreaThreshold(obstacle)
            }

            DirectionZone.FRONT_LEFT,
            DirectionZone.FRONT_RIGHT -> {
                if (obstacle.boundingBox.maxY < sideBottomThreshold(obstacle)) return false
                hasEnoughSideObstacleEvidence(obstacle)
            }

            DirectionZone.LEFT,
            DirectionZone.RIGHT -> {
                if (obstacle.boundingBox.maxY < sideBottomThreshold(obstacle)) return false
                hasEnoughSideObstacleEvidence(obstacle)
            }
        }
    }

    private fun isCloseEnoughForCenterAnnouncement(obstacle: DetectedObstacle): Boolean {
        if (obstacle.distance == DistanceLevel.NEAR) return true
        val minBottomY = when (obstacle.category) {
            ObstacleCategory.PERSON -> MIN_PERSON_CENTER_BOTTOM_Y
            ObstacleCategory.BICYCLE,
            ObstacleCategory.VEHICLE -> MIN_DYNAMIC_CENTER_BOTTOM_Y
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> staticGate(obstacle.className).minBottomY
        }
        return obstacle.boundingBox.maxY >= minBottomY
    }

    private fun centerAreaThreshold(obstacle: DetectedObstacle): Float {
        return when (obstacle.category) {
            ObstacleCategory.PERSON -> MIN_PERSON_CENTER_AREA_RATIO
            ObstacleCategory.BICYCLE -> MIN_BICYCLE_CENTER_AREA_RATIO
            ObstacleCategory.VEHICLE -> MIN_VEHICLE_CENTER_AREA_RATIO
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> staticGate(obstacle.className).centerAreaRatio
        }
    }

    private fun sideAreaThreshold(obstacle: DetectedObstacle): Float {
        return when (obstacle.category) {
            ObstacleCategory.PERSON -> MIN_PERSON_SIDE_AREA_RATIO
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> staticGate(obstacle.className).sideAreaRatio
            else -> MIN_SIDE_OBSTACLE_AREA_RATIO
        }
    }

    private fun sideBottomThreshold(obstacle: DetectedObstacle): Float {
        return when (obstacle.category) {
            ObstacleCategory.PERSON -> MIN_PERSON_SIDE_BOTTOM_Y
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> staticGate(obstacle.className).minBottomY
            else -> MIN_SIDE_OBSTACLE_BOTTOM_Y
        }
    }

    private fun hasEnoughSideObstacleEvidence(obstacle: DetectedObstacle): Boolean {
        val minUrgency = if (obstacle.category == ObstacleCategory.PERSON) {
            UrgencyLevel.MEDIUM
        } else {
            UrgencyLevel.HIGH
        }
        return obstacle.urgency >= minUrgency &&
            obstacle.areaRatio >= sideAreaThreshold(obstacle)
    }

    private fun staticGate(className: String): StaticObstacleGate {
        val normalized = className.lowercase()
        return if (normalized in ROADSIDE_STATIC_CLASS_NAMES) {
            StaticObstacleGate(
                minBottomY = MIN_ROADSIDE_STATIC_BOTTOM_Y,
                centerAreaRatio = MIN_ROADSIDE_STATIC_CENTER_AREA_RATIO,
                sideAreaRatio = MIN_ROADSIDE_STATIC_SIDE_AREA_RATIO,
            )
        } else {
            StaticObstacleGate(
                minBottomY = MIN_STATIC_CENTER_BOTTOM_Y,
                centerAreaRatio = MIN_STATIC_CENTER_AREA_RATIO,
                sideAreaRatio = MIN_SIDE_OBSTACLE_AREA_RATIO,
            )
        }
    }

    private data class StaticObstacleGate(
        val minBottomY: Float,
        val centerAreaRatio: Float,
        val sideAreaRatio: Float,
    )

    private fun createNarrowingEvent(snapshot: SceneSnapshot, now: Long): SceneEvent {
        return SceneEvent(
            timestamp = now,
            category = EventCategory.NARROWING,
            priority = EventPriority.MEDIUM,
            messageKey = SceneEventMessageKeys.NARROWING,
            expiresAt = now + 4000,
            dedupeKey = "narrowing",
            confidence = snapshot.connectivity.narrowingConfidence,
            severity = snapshot.connectivity.narrowingSeverity
        )
    }

    /**
     * The obstacle events [generate] makes from [obstacles], before any event exists: which tracked
     * obstacles pass the announcement gates, grouped one event per zone, in event order.
     *
     * Pure, so an evaluation can ask which obstacles an obstacle prompt speaks for by calling the very
     * code that decided it.
     */
    internal fun announcedObstacleGroups(obstacles: List<DetectedObstacle>): List<ObstacleZoneGroup> {
        val today = obstacles.filter(::shouldAnnounceObstacle).groupBy { it.zone }
        val gate = config.detFirst.metricGate
        // A zone with anything today's gates admit says what it says today: a car far off does not change its word.
        val metricOnly = if (gate == null) emptyMap() else obstacles.filter { it.zone !in today && passesMetricGate(it, gate) }.groupBy { it.zone }
        return today.map { (zone, zoneObstacles) -> zoneGroup(zone, zoneObstacles, metricOnly = false) } +
            metricOnly.map { (zone, zoneObstacles) -> zoneGroup(zone, zoneObstacles, metricOnly = true) }
    }

    private fun zoneGroup(zone: DirectionZone, zoneObstacles: List<DetectedObstacle>, metricOnly: Boolean): ObstacleZoneGroup {
        val primaryObstacle = zoneObstacles.maxWithOrNull(
            compareBy<DetectedObstacle> { it.urgency.value }
                .thenBy { obstacleCategoryPriority(it.category) }
                .thenBy { it.confidence }
                .thenBy { it.areaRatio }
        ) ?: zoneObstacles.first()
        val maxUrgency = zoneObstacles.maxOf { it.urgency }
        return ObstacleZoneGroup(
            zone = zone,
            obstacles = zoneObstacles,
            primary = primaryObstacle,
            priority = obstacleEventPriority(primaryObstacle, maxUrgency),
            // 用该方位里**最近**的那个障碍物定紧迫度：主障碍物是按紧急度/类别选出来的，
            // 未必是离得最近的，而"要不要立刻停下"取决于最近的那个。
            nearestDistance = if (zoneObstacles.any(::speechNear)) DistanceLevel.NEAR else zoneObstacles.minOf { it.distance },
            metricOnly = metricOnly,
        )
    }

    /**
     * Whether the measured distance is one to act on: a detected box with a valid ground contact, at a phone
     * height someone stated. Predicted frames keep the estimate of the last match.
     */
    private fun hasMeasuredDistance(obstacle: DetectedObstacle): Boolean {
        val estimate = obstacle.distanceEstimate ?: return false
        return obstacle.source == ObstacleSource.DETECTION &&
            estimate.contact.validity == ContactValidity.VALID &&
            (estimate.heightSource == HeightSource.PRESET || estimate.heightSource == HeightSource.CALIBRATED) &&
            estimate.contact.lowerM != null
    }

    /**
     * Admits what today's gates hold back only for being high in the image or FAR: its measured distance stands
     * in for those two. Everything else today asks of an obstacle it asks too. It does not read [speechNear], so
     * changing [DetFirstConfig.nearMeters] cannot change what is admitted.
     */
    private fun passesMetricGate(obstacle: DetectedObstacle, gate: MetricGateConfig): Boolean = metricGateHold(obstacle, gate) == null

    /** What holds [obstacle] at the metric gate, for a report of why; null when nothing does. */
    internal fun metricGateHold(obstacle: DetectedObstacle, gate: MetricGateConfig): String? {
        if (!obstacle.isStable(minFrames = gate.minStableFrames)) return "not stable"
        if (obstacle.confidence < MIN_OBSTACLE_CONFIDENCE_TO_ANNOUNCE) return "low confidence"
        if (!hasMeasuredDistance(obstacle)) return "no measured distance"
        if (obstacle.distanceEstimate!!.contact.lowerM!! > metricThresholdM(obstacle, gate)) return "farther than the gate"
        val evidence = when (obstacle.zone) {
            DirectionZone.CENTER -> obstacle.urgency >= UrgencyLevel.CRITICAL ||
                obstacle.distance == DistanceLevel.NEAR ||
                obstacle.areaRatio >= centerAreaThreshold(obstacle)
            else -> hasEnoughSideObstacleEvidence(obstacle)
        }
        return if (evidence) null else if (obstacle.zone == DirectionZone.CENTER) "too small ahead" else "too little evidence at the side"
    }

    /** Whether today's gates admit [obstacle], for a report of why. */
    internal fun passesTodaysGates(obstacle: DetectedObstacle): Boolean = shouldAnnounceObstacle(obstacle)

    private fun metricThresholdM(obstacle: DetectedObstacle, gate: MetricGateConfig): Float {
        val ahead = isForwardZone(obstacle.zone)
        return when (obstacle.category) {
            ObstacleCategory.BICYCLE,
            ObstacleCategory.VEHICLE -> if (ahead) gate.vehicleAheadM else gate.vehicleSideM
            ObstacleCategory.PERSON -> if (ahead) gate.personAheadM else gate.personSideM
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> if (obstacle.className.lowercase() in ROADSIDE_STATIC_CLASS_NAMES) gate.roadsideStaticM else gate.staticM
        }
    }

    /** NEAR as a prompt says it, after admission: today's, or by measured distance within [DetFirstConfig.nearMeters]. */
    private fun speechNear(obstacle: DetectedObstacle): Boolean {
        if (obstacle.distance == DistanceLevel.NEAR) return true
        val nearMeters = config.detFirst.nearMeters ?: return false
        return hasMeasuredDistance(obstacle) && obstacle.distanceEstimate!!.contact.lowerM!! < nearMeters
    }

    /** The priority [obstacle]'s event would take were it alone in its zone. */
    internal fun ownObstaclePriority(obstacle: DetectedObstacle): EventPriority =
        obstacleEventPriority(obstacle, obstacle.urgency)

    /** The events [groups] make, for a check of what they say. */
    internal fun obstacleEventsFor(groups: List<ObstacleZoneGroup>, now: Long): List<SceneEvent> = createObstacleEvents(groups, now)

    private fun createObstacleEvents(
        groups: List<ObstacleZoneGroup>,
        now: Long,
    ): List<SceneEvent> = groups.map { group ->
        SceneEvent(
            timestamp = now,
            category = EventCategory.OBSTACLE,
            priority = group.priority,
            messageKey = obstacleMessageKey(group.zone, group.primary.category),
            messageParams = mapOf("count" to group.obstacles.size.toString()),
            expiresAt = now + 3000,
            dedupeKey = if (group.metricOnly) "obstacle_metric_${group.zone.name}" else "obstacle_${group.zone.name}",
            cooldownKeys = if (group.metricOnly) emptySet() else obstacleCooldownKeys(listOf(group.zone)),
            relatedZones = listOf(group.zone),
            distance = group.nearestDistance.takeIf { config.enableProximityPrefix },
            components = listOf(componentOf(group)),
        )
    }

    /** What [group]'s event can speak for. */
    internal fun componentOf(group: ObstacleZoneGroup): EventComponent = EventComponent(
        zone = group.zone,
        priority = group.priority,
        primaryTrackId = group.primary.id,
        cooldownKeys = if (group.metricOnly) emptySet() else obstacleCooldownKeys(listOf(group.zone)),
        admission = if (group.metricOnly) Admission.METRIC_ONLY else Admission.TODAY,
        hazards = group.obstacles.map { obstacle ->
            HazardRef(
                trackId = obstacle.id,
                category = obstacle.category,
                todayNear = obstacle.distance == DistanceLevel.NEAR,
                speechNear = speechNear(obstacle),
                ownPriority = ownObstaclePriority(obstacle),
                source = obstacle.source,
            )
        },
    )

    private fun obstacleMessageKey(
        zone: DirectionZone,
        category: ObstacleCategory,
    ): String = SceneEventMessageKeys.obstacle(
        zonePart = SceneEventMessageKeys.zonePart(zone),
        suffix = obstacleCategorySuffix(category),
    )

    /** See [obstacleSpeechWord]. */
    internal fun obstacleCategorySuffix(category: ObstacleCategory): String? = obstacleSpeechWord(category)

    private fun obstacleCategoryPriority(category: ObstacleCategory): Int {
        return when (category) {
            ObstacleCategory.VEHICLE -> 3
            ObstacleCategory.PERSON,
            ObstacleCategory.BICYCLE -> 2
            ObstacleCategory.STATIC_OBSTACLE,
            ObstacleCategory.UNKNOWN -> 1
        }
    }

    private fun obstacleEventPriority(
        obstacle: DetectedObstacle,
        maxUrgency: UrgencyLevel,
    ): EventPriority {
        val basePriority = when (maxUrgency) {
            UrgencyLevel.CRITICAL -> EventPriority.CRITICAL
            UrgencyLevel.HIGH -> EventPriority.HIGH
            else -> EventPriority.MEDIUM
        }
        if (isForwardVehicleObstacle(obstacle)) {
            return EventPriority.CRITICAL
        }
        return if (isForwardDynamicObstacle(obstacle) && basePriority.value < EventPriority.HIGH.value) {
            EventPriority.HIGH
        } else {
            basePriority
        }
    }

    private fun isForwardDynamicObstacle(obstacle: DetectedObstacle): Boolean {
        val isDynamic = obstacle.category == ObstacleCategory.PERSON ||
            obstacle.category == ObstacleCategory.BICYCLE ||
            obstacle.category == ObstacleCategory.VEHICLE
        return isDynamic && isForwardZone(obstacle.zone)
    }

    private fun isForwardVehicleObstacle(obstacle: DetectedObstacle): Boolean {
        return obstacle.category == ObstacleCategory.VEHICLE && isForwardZone(obstacle.zone)
    }

    private fun isForwardZone(zone: DirectionZone): Boolean {
        return zone == DirectionZone.CENTER ||
            zone == DirectionZone.FRONT_LEFT ||
            zone == DirectionZone.FRONT_RIGHT
    }

    private fun createIntersectionEvent(now: Long): SceneEvent {
        return SceneEvent(
            timestamp = now,
            category = EventCategory.INTERSECTION,
            priority = EventPriority.LOW,
            messageKey = SceneEventMessageKeys.INTERSECTION,
            expiresAt = now + 5000,
            dedupeKey = "intersection"
        )
    }

    private fun createTrafficLightEvent(now: Long): SceneEvent {
        return SceneEvent(
            timestamp = now,
            category = EventCategory.TRAFFIC_LIGHT,
            priority = EventPriority.LOW,
            messageKey = SceneEventMessageKeys.TRAFFIC_LIGHT,
            expiresAt = now + 5000,
            dedupeKey = "traffic_light"
        )
    }

    private fun createRoadWarningEvent(roadSafety: RoadSafetyState, now: Long): SceneEvent {
        val messageKey = if (roadSafety.hasVehicleOnRoad) {
            SceneEventMessageKeys.ROAD_WARNING_VEHICLE
        } else {
            SceneEventMessageKeys.ROAD_WARNING
        }

        return SceneEvent(
            timestamp = now,
            category = EventCategory.ROAD_WARNING,
            priority = EventPriority.HIGH,
            messageKey = messageKey,
            expiresAt = now + 5000,
            dedupeKey = if (roadSafety.hasVehicleOnRoad) {
                "road_warning_vehicle"
            } else {
                "road_warning_area"
            },
            confidence = roadSafety.dangerConfidence
        )
    }

    private fun createGroundChangeEvent(change: GroundTypeChange, now: Long): SceneEvent {
        val messageKey = when (change.to) {
            GroundType.ROAD -> SceneEventMessageKeys.GROUND_TO_ROAD
            GroundType.TERRAIN -> SceneEventMessageKeys.GROUND_TO_TERRAIN
            GroundType.SIDEWALK -> SceneEventMessageKeys.GROUND_TO_SIDEWALK
            GroundType.INDOOR -> SceneEventMessageKeys.GROUND_TO_INDOOR
            else -> SceneEventMessageKeys.GROUND_CHANGE
        }

        return SceneEvent(
            timestamp = now,
            category = EventCategory.GROUND_CHANGE,
            priority = EventPriority.MEDIUM,
            messageKey = messageKey,
            messageParams = mapOf(
                "from" to change.from.name.lowercase(),
                "to" to change.to.name.lowercase()
            ),
            expiresAt = now + 4000,
            dedupeKey = "ground_change_${change.to.name}"
        )
    }

    private fun obstacleCooldownKeys(zones: List<DirectionZone>): Set<String> {
        val keys = zones.mapTo(mutableSetOf()) { "obstacle_${it.name}" }
        if (zones.any { it == DirectionZone.CENTER }) {
            keys.add("obstacle_PRIMARY_CENTER")
        }
        if (zones.any {
                it == DirectionZone.FRONT_LEFT ||
                    it == DirectionZone.FRONT_RIGHT
            }
        ) {
            keys.add("obstacle_PRIMARY_FRONT")
        }
        if (zones.any {
                it == DirectionZone.LEFT ||
                    it == DirectionZone.RIGHT
            }
        ) {
            keys.add("obstacle_PRIMARY_SIDE")
        }
        return keys
    }
}

/**
 * One zone's obstacle event before it is made ([EventGenerator.announcedObstacleGroups]): what it
 * speaks for. The event names [primary]'s category and takes [priority]. Its distance comes from
 * [nearestDistance], even if a different obstacle supplied the category.
 */
internal data class ObstacleZoneGroup(
    val zone: DirectionZone,
    /** Every announced obstacle in [zone], in tracker order. */
    val obstacles: List<DetectedObstacle>,
    val primary: DetectedObstacle,
    val priority: EventPriority,
    val nearestDistance: DistanceLevel,
    /** Nothing in [zone] passes today's gates: these pass by measured distance alone. */
    val metricOnly: Boolean = false,
)
