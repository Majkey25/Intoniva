package com.tuneitall.tuner.music

import com.tuneitall.tuner.audio.BloodDsp
import kotlin.math.sqrt

data class ChordMatch(val chord: Chord, val confidence: Double)

data class ChordEvent(
    override val startMillis: Long,
    override val endMillis: Long,
    val chord: Chord,
    override val confidence: Double,
) : SongEvent {
    init {
        require(startMillis >= 0L)
        require(endMillis > startMillis)
        require(confidence in 0.0..1.0)
    }
}

fun chordEventAt(events: List<ChordEvent>, positionMillis: Long): ChordEvent? {
    return songEventAt(events, positionMillis)
}

fun matchChord(chroma: DoubleArray): ChordMatch? {
    require(chroma.size == PITCH_CLASS_COUNT)
    require(chroma.all { it.isFinite() && it >= 0.0 })
    val chromaNorm = sqrt(chroma.sumOf { it * it })
    if (chromaNorm < MIN_CHROMA_NORM) return null
    var best: ChordMatch? = null
    var secondScore = Double.NEGATIVE_INFINITY

    for (quality in ChordQuality.entries) {
        val templateNorm = sqrt(quality.intervals.size.toDouble())
        for (root in 0 until PITCH_CLASS_COUNT) {
            val chord = Chord(root, quality)
            val score = chord.pitchClasses.sumOf(chroma::get) / (chromaNorm * templateNorm)
            if (best == null || score > best.confidence) {
                secondScore = best?.confidence ?: secondScore
                best = ChordMatch(chord, score.coerceIn(0.0, 1.0))
            } else if (score > secondScore) {
                secondScore = score
            }
        }
    }
    val winner = requireNotNull(best)
    if (winner.confidence < MIN_TEMPLATE_SCORE || winner.confidence - secondScore < MIN_SCORE_MARGIN) return null
    return winner
}

class StreamingChordAnalyzer internal constructor(
    sampleRate: Int,
    private val mode: SongAnalysisMode = SongAnalysisMode.CHORDS,
    maxDurationSeconds: Int = MAX_ANALYSIS_SECONDS,
) {
    private val extractor = StreamingHarmonicFeatureExtractor(sampleRate, maxDurationSeconds)

    init {
        require(mode != SongAnalysisMode.NOTES)
    }

    fun accept(samples: FloatArray) = extractor.accept(samples)

    fun finish(): List<ChordEvent> = analyzeChords(extractor.finish(), mode, extractor.durationMillis)
}

internal fun analyzeChords(
    frames: List<HarmonicFrame>,
    mode: SongAnalysisMode,
    songEndMillis: Long,
    isCancelled: () -> Boolean = { false },
): List<ChordEvent> {
    checkAnalysisCancellation(isCancelled)
    require(mode != SongAnalysisMode.NOTES)
    if (frames.isEmpty() || songEndMillis <= 0L) return emptyList()
    val chords = if (mode == SongAnalysisMode.POWER) POWER_TEMPLATES else INSTRUCTIONAL_TEMPLATES
    val evidence = frames.map(::FrameEvidence)
    val chordStarts = BooleanArray(frames.size) { evidence[it].observedPitchClasses.countOneBits() >= 2 }
    val states = viterbi(frames.size, chords.size + 1, frames, chordStarts = chordStarts) { frameIndex ->
        checkAnalysisCancellation(isCancelled)
        emissionScores(evidence, frameIndex, chords, mode)
    }
    val events = mutableListOf<ChordEvent>()
    var activeState = states.first()
    var activeStart = frames.first().startMillis
    var confidenceTotal = stateConfidence(evidence, 0, chords, mode, activeState)
    var confidenceCount = 1
    var activeFrameStart = 0

    fun close(endMillis: Long, endFrame: Int) {
        if (activeState == 0 || endMillis <= activeStart) return
        val sourceChord = chords[activeState - 1].chord
        val segment = frames.subList(activeFrameStart, endFrame)
        val bass = detectInversionBass(sourceChord, segment, activeStart, endMillis)
        val chord = sourceChord.copy(bassPitchClass = bass)
        val confidence = (confidenceTotal / confidenceCount).coerceIn(0.0, 1.0)
        val spectralFlatness = segment.sumOf { it.spectralFlatness.toDouble() } / segment.size
        if (confidence < MIN_EVENT_CONFIDENCE || spectralFlatness >= MAX_EVENT_SPECTRAL_FLATNESS) return
        events += ChordEvent(
            startMillis = activeStart,
            endMillis = endMillis,
            chord = chord,
            confidence = confidence,
        )
    }

    for (index in 1 until states.size) {
        checkAnalysisCancellation(isCancelled)
        val state = states[index]
        if (state != activeState) {
            // Half-overlapping windows represent their centers; a change lies between adjacent centers.
            val boundary = (frames[index].startMillis +
                (frames[index].startMillis - frames[index - 1].startMillis) / 2).coerceAtMost(songEndMillis)
            close(boundary, index)
            activeState = state
            activeStart = boundary
            activeFrameStart = index
            confidenceTotal = 0.0
            confidenceCount = 0
        }
        confidenceTotal += stateConfidence(evidence, index, chords, mode, state)
        confidenceCount++
    }
    close(songEndMillis, frames.size)
    val accepted = mergeChordGaps(events.filter { it.durationMillis >= MIN_EVENT_MILLIS })
    return if (mode == SongAnalysisMode.CHORDS) refineChordQualities(accepted, frames, evidence, isCancelled) else accepted
}

private data class QualitySegment(var start: Int, var end: Int, val state: Int)

private fun refineChordQualities(
    events: List<ChordEvent>,
    frames: List<HarmonicFrame>,
    evidence: List<FrameEvidence>,
    isCancelled: () -> Boolean,
): List<ChordEvent> = buildList {
    var eventIndex = 0
    var frameIndex = 0
    fun boundary(index: Int): Long = if (index == 0) frames.first().startMillis else {
        frames[index].startMillis + (frames[index].startMillis - frames[index - 1].startMillis) / 2
    }
    while (eventIndex < events.size) {
        checkAnalysisCancellation(isCancelled)
        val firstEvent = eventIndex
        val start = events[eventIndex].startMillis
        val root = events[eventIndex].chord.rootPitchClass
        var end = events[eventIndex++].endMillis
        while (eventIndex < events.size && events[eventIndex].startMillis == end &&
            events[eventIndex].chord.rootPitchClass == root
        ) end = events[eventIndex++].endMillis
        while (frameIndex < frames.size && boundary(frameIndex) < start) frameIndex++
        val firstFrame = frameIndex
        while (frameIndex < frames.size && boundary(frameIndex) < end) frameIndex++
        val segmentFrames = frames.subList(firstFrame, frameIndex)
        val segmentEvidence = evidence.subList(firstFrame, frameIndex)
        if (segmentFrames.isEmpty()) {
            addAll(events.subList(firstEvent, eventIndex))
            continue
        }
        val templates = INSTRUCTIONAL_TEMPLATES_BY_ROOT[root]
        val qualities = templates.map(ChordTemplate::chord)
        var baselineEvent = firstEvent
        val baselineStates = IntArray(segmentFrames.size) { index ->
            val time = boundary(firstFrame + index)
            while (baselineEvent + 1 < eventIndex && time >= events[baselineEvent].endMillis) baselineEvent++
            qualities.indexOfFirst { it.quality == events[baselineEvent].chord.quality } + 1
        }
        val states = viterbi(segmentFrames.size, qualities.size + 1, segmentFrames, qualities, baselineStates) { index ->
            checkAnalysisCancellation(isCancelled)
            val local = DoubleArray(templates.size) { qualityEmission(segmentEvidence, index, templates[it]) }
            val baseline = baselineStates[index] - 1
            if (local[baseline] == INVALID_EMISSION) local[baseline] = chordEmission(segmentEvidence[index], templates[baseline])
            val best = local.max()
            DoubleArray(qualities.size + 1) { state ->
                if (state == 0) Double.NEGATIVE_INFINITY else {
                    val score = local[state - 1]
                    if (best - score <= CONTEXT_TIE_MARGIN) score +
                        CONTEXT_TIE_WEIGHT * contextEmission(segmentEvidence[index], templates[state - 1]) else score
                }
            }
        }
        fun time(index: Int): Long = when (index) {
            0 -> start
            states.size -> end
            else -> boundary(firstFrame + index)
        }
        val segments = mutableListOf<QualitySegment>()
        states.forEachIndexed { index, state ->
            if (segments.lastOrNull()?.state == state) segments.last().end = index + 1
            else segments += QualitySegment(index, index + 1, state)
        }
        var index = 0
        while (index < segments.size && segments.size > 1) {
            checkAnalysisCancellation(isCancelled)
            val segment = segments[index]
            if (time(segment.end) - time(segment.start) >= MIN_EVENT_MILLIS) {
                index++
                continue
            }
            val neighbor = listOf(index - 1, index + 1).filter { it in segments.indices }.maxBy { candidate ->
                val template = templates[segments[candidate].state - 1]
                (segment.start until segment.end).sumOf { qualityEmission(segmentEvidence, it, template) }
            }
            segments[neighbor].start = minOf(segments[neighbor].start, segment.start)
            segments[neighbor].end = maxOf(segments[neighbor].end, segment.end)
            segments.removeAt(index)
            index = maxOf(0, index - 1)
            if (index + 1 < segments.size && segments[index].state == segments[index + 1].state) {
                segments[index].end = segments.removeAt(index + 1).end
            }
        }
        for (segment in segments) {
            val segmentStart = time(segment.start)
            val segmentEnd = time(segment.end)
            val confidence = events.subList(firstEvent, eventIndex).sumOf { event ->
                val overlap = (minOf(event.endMillis, segmentEnd) - maxOf(event.startMillis, segmentStart)).coerceAtLeast(0L)
                overlap * event.confidence
            } / (segmentEnd - segmentStart)
            val chord = qualities[segment.state - 1]
            add(ChordEvent(segmentStart, segmentEnd, chord.copy(bassPitchClass = detectInversionBass(
                chord, segmentFrames.subList(segment.start, segment.end), segmentStart, segmentEnd,
            )), confidence.coerceIn(0.0, 1.0)))
        }
    }
}

/** One chord candidate with its pitch-class lookups resolved once instead of for every analyzed frame. */
private class ChordTemplate(val chord: Chord) {
    val root = chord.rootPitchClass
    val inside = chord.pitchClasses.toIntArray()
    val outside = (0 until PITCH_CLASS_COUNT).filterNot(chord.pitchClasses::contains).toIntArray()
    val mask = pitchClassMask(chord.pitchClasses::contains)
    val defining = DEFINING_INTERVALS.getValue(chord.quality).toPitchClasses(root)
    val bonus = BONUS_INTERVALS.getValue(chord.quality).toPitchClasses(root)
    val penalty = QUALITY_PRIOR_PENALTY.getValue(chord.quality)
    val ambiguous = chord.pitchClasses in AMBIGUOUS_PITCH_CLASS_SETS

    private fun Set<Int>.toPitchClasses(root: Int) = map { (root + it) % PITCH_CLASS_COUNT }.toIntArray()
}

private inline fun pitchClassMask(contains: (Int) -> Boolean): Int {
    var mask = 0
    for (pitchClass in 0 until PITCH_CLASS_COUNT) if (contains(pitchClass)) mask = mask or (1 shl pitchClass)
    return mask
}

/** Pitch classes at or above the chord-note ratio of the strongest one, as a bit mask. */
private fun chordNoteMask(chroma: FloatArray): Int {
    val minimum = chroma.max() * MIN_CHORD_NOTE_RATIO
    return pitchClassMask { chroma[it] >= minimum && chroma[it] > 0f }
}

/** Frame facts that every chord candidate shares. */
private class FrameEvidence(val frame: HarmonicFrame) {
    val observedPitchClasses = chordNoteMask(frame.observedChroma)
    val chromaPitchClasses = chordNoteMask(frame.chroma)
    val contextPitchClasses = chordNoteMask(frame.contextChroma)
    // Alternative fundamentals inferred from one spectral note are not simultaneous chord notes.
    val supportsChords = frame.tonalStrength >= MIN_TONAL_STRENGTH &&
        chordNoteMask(frame.observedChordChroma).countOneBits() >= 2
    // Zero unless both observations agree on exactly the same voicing.
    val voicing = observedPitchClasses.takeIf { it == chordNoteMask(frame.independentChroma) } ?: 0
    val chromaOrder = ascendingPitchClasses(frame.chroma)
    val observedOrder = ascendingPitchClasses(frame.observedChroma)
}

private fun ascendingPitchClasses(chroma: FloatArray): IntArray {
    val order = IntArray(PITCH_CLASS_COUNT) { it }
    for (index in 1 until order.size) {
        val pitchClass = order[index]
        var position = index
        while (position > 0 && chroma[order[position - 1]] > chroma[pitchClass]) {
            order[position] = order[position - 1]
            position--
        }
        order[position] = pitchClass
    }
    return order
}

private fun qualityEmission(evidence: List<FrameEvidence>, index: Int, template: ChordTemplate): Double {
    if (!hasStableDefiningIntervals(evidence, index, template)) return INVALID_EMISSION
    val score = chordEmission(evidence[index], template)
    val exactVoicing = hasStableObservedVoicing(evidence, index, template)
    val observed = (exactVoicing && !template.ambiguous) ||
        (hasObservedIntervals(evidence[index], template) &&
            ((index > 0 && hasObservedIntervals(evidence[index - 1], template)) ||
                (index < evidence.lastIndex && hasObservedIntervals(evidence[index + 1], template))))
    if (template.defining.isNotEmpty() && !observed) return INVALID_EMISSION
    // An exact independently observed voicing must not lose to a subset favored by harmonic averaging.
    if (observed && exactVoicing) return 1.0
    return if (score > 0.0 && observed) score + template.penalty else score
}

private fun emissionScores(
    evidence: List<FrameEvidence>,
    frameIndex: Int,
    chords: List<ChordTemplate>,
    mode: SongAnalysisMode,
): DoubleArray {
    val active = evidence[frameIndex]
    val frame = active.frame
    val localScores = DoubleArray(chords.size)
    val native = BloodDsp.available && active.supportsChords &&
        BloodDsp.scores(frame.chroma, frame.bassChroma, active.chromaPitchClasses,
            if (mode == SongAnalysisMode.POWER) POWER_BANK else INSTRUCTIONAL_BANK, localScores)
    for (index in chords.indices) {
        if (!native) {
            localScores[index] = stateConfidence(evidence, frameIndex, chords, mode, index + 1)
        } else if (mode == SongAnalysisMode.CHORDS && !hasStableDefiningIntervals(evidence, frameIndex, chords[index])) {
            localScores[index] = INVALID_EMISSION
        }
    }
    if (mode == SongAnalysisMode.CHORDS && active.voicing != 0) {
        val observed = chords.indices.filter {
            hasStableObservedVoicing(evidence, frameIndex, chords[it])
        }.singleOrNull()
        // Keep bass/context ranking when the same pitch set has several valid chord names.
        if (observed != null && localScores[observed] > 0.0) localScores[observed] = 1.0
    }
    // Resolve the root first so extension evidence cannot turn a chord into its relative chord.
    val root = chords[localScores.indices.maxBy(localScores::get)].root
    chords.forEachIndexed { index, template ->
        if (template.root == root && localScores[index] > 0.0) {
            val weakest = template.inside.minOf(frame.chroma::get)
            val strongest = template.inside.maxOf(frame.chroma::get)
            val noteBalance = weakest / strongest.coerceAtLeast(MIN_DEFINING_SALIENCE)
            localScores[index] = (localScores[index] + template.penalty * noteBalance).coerceAtMost(1.0)
        }
    }
    val bestLocal = localScores.max()
    return DoubleArray(chords.size + 1).also { scores ->
        scores[0] = NO_CHORD_BASE + NO_CHORD_TONAL_WEIGHT * (1.0 - frame.tonalStrength)
        chords.forEachIndexed { index, template ->
            val local = localScores[index]
            scores[index + 1] = if (bestLocal - local <= CONTEXT_TIE_MARGIN) {
                (local + CONTEXT_TIE_WEIGHT * contextEmission(active, template)).coerceAtMost(1.0)
            } else {
                local
            }
        }
    }
}

private fun stateConfidence(
    evidence: List<FrameEvidence>,
    frameIndex: Int,
    chords: List<ChordTemplate>,
    mode: SongAnalysisMode,
    state: Int,
): Double {
    if (state == 0) return 0.0
    val template = chords[state - 1]
    return if (mode == SongAnalysisMode.CHORDS && !hasStableDefiningIntervals(evidence, frameIndex, template)) {
        INVALID_EMISSION
    } else {
        chordEmission(evidence[frameIndex], template)
    }
}

private fun chordEmission(evidence: FrameEvidence, template: ChordTemplate): Double =
    chordEmission(evidence, template, evidence.frame.chroma, evidence.chromaPitchClasses)

private fun contextEmission(evidence: FrameEvidence, template: ChordTemplate): Double =
    chordEmission(evidence, template, evidence.frame.contextChroma, evidence.contextPitchClasses)

private fun chordEmission(
    evidence: FrameEvidence,
    template: ChordTemplate,
    chroma: FloatArray,
    chromaPitchClasses: Int,
): Double {
    if (!evidence.supportsChords || (template.mask and chromaPitchClasses).countOneBits() < 2) return 0.0
    var insideTotal = 0.0
    var minimum = Double.POSITIVE_INFINITY
    for (pitchClass in template.inside) {
        val value = chroma[pitchClass].toDouble()
        insideTotal += value
        if (value < minimum) minimum = value
    }
    var outsideTotal = 0.0
    for (pitchClass in template.outside) outsideTotal += chroma[pitchClass]
    var extensionBonus = 0.0
    for (pitchClass in template.bonus) extensionBonus += EXTENSION_BONUS * chroma[pitchClass]
    val bassRoot = evidence.frame.bassChroma[template.root]
    return (
        IN_CHORD_WEIGHT * (insideTotal / template.inside.size) + MINIMUM_NOTE_WEIGHT * minimum +
            BASS_ROOT_WEIGHT * bassRoot - OUT_OF_CHORD_WEIGHT * (outsideTotal / template.outside.size) +
            extensionBonus - template.penalty
    ).coerceIn(0.0, 1.0)
}

private fun hasStableObservedVoicing(evidence: List<FrameEvidence>, index: Int, template: ChordTemplate): Boolean =
    evidence[index].voicing == template.mask &&
        ((index > 0 && evidence[index - 1].voicing == template.mask) ||
            (index < evidence.lastIndex && evidence[index + 1].voicing == template.mask))

private fun hasStableDefiningIntervals(evidence: List<FrameEvidence>, index: Int, template: ChordTemplate): Boolean {
    if (template.defining.isEmpty() ||
        (!template.ambiguous && hasStableObservedVoicing(evidence, index, template))
    ) return true
    if (!hasInferredIntervals(evidence[index], template)) return false
    return (index > 0 && hasInferredIntervals(evidence[index - 1], template)) ||
        (index < evidence.lastIndex && hasInferredIntervals(evidence[index + 1], template))
}

private fun hasInferredIntervals(evidence: FrameEvidence, template: ChordTemplate): Boolean =
    hasDefiningIntervals(evidence.frame.chroma, evidence.chromaOrder, template)

private fun hasObservedIntervals(evidence: FrameEvidence, template: ChordTemplate): Boolean =
    hasDefiningIntervals(evidence.frame.observedChroma, evidence.observedOrder, template)

private fun hasDefiningIntervals(chroma: FloatArray, ascending: IntArray, template: ChordTemplate): Boolean {
    // The median outside note comes from the shared order, so no candidate sorts the frame again.
    var remaining = template.outside.size / 2
    var median = 0f
    for (pitchClass in ascending) {
        if (template.mask and (1 shl pitchClass) != 0) continue
        if (remaining-- == 0) {
            median = chroma[pitchClass]
            break
        }
    }
    val threshold = maxOf(MIN_DEFINING_SALIENCE, DEFINING_OUTSIDE_RATIO * median)
    return template.defining.all { chroma[it] >= threshold }
}

private fun detectInversionBass(chord: Chord, frames: List<HarmonicFrame>, startMillis: Long, endMillis: Long): Int? {
    val supportedMillis = LongArray(PITCH_CLASS_COUNT)
    val supportedFrames = IntArray(PITCH_CLASS_COUNT)
    frames.forEachIndexed { index, frame ->
        val candidate = chord.pitchClasses.maxBy(frame.observedBassChroma::get)
        val value = frame.observedBassChroma[candidate]
        val root = frame.observedBassChroma[chord.rootPitchClass]
        if (candidate != chord.rootPitchClass && value >= MIN_INVERSION_SALIENCE && value >= INVERSION_ROOT_RATIO * root) {
            val start = if (index == 0) startMillis else
                frame.startMillis + (frame.startMillis - frames[index - 1].startMillis) / 2
            val end = frames.getOrNull(index + 1)?.let {
                it.startMillis + (it.startMillis - frame.startMillis) / 2
            } ?: endMillis
            supportedMillis[candidate] += (minOf(end, endMillis) - maxOf(start, startMillis)).coerceAtLeast(0L)
            supportedFrames[candidate]++
        }
    }
    val dominant = supportedMillis.indices.maxBy(supportedMillis::get)
    // A passing bass must not label the entire segment as an inversion.
    return dominant.takeIf {
        supportedFrames[it] >= MIN_INVERSION_FRAMES &&
            supportedMillis[it] * 2 > endMillis - startMillis
    }
}

internal fun viterbi(emissions: List<DoubleArray>, frames: List<HarmonicFrame>): IntArray {
    require(emissions.size == frames.size)
    val stateCount = emissions.first().size
    require(stateCount >= 2 && emissions.all { it.size == stateCount })
    return viterbi(emissions.size, stateCount, frames, emissionAt = emissions::get)
}

private inline fun viterbi(
    frameCount: Int,
    stateCount: Int,
    frames: List<HarmonicFrame>,
    chords: List<Chord> = emptyList(),
    baselineStates: IntArray = IntArray(0),
    chordStarts: BooleanArray = BooleanArray(0),
    emissionAt: (Int) -> DoubleArray,
): IntArray {
    val qualityTransitions = List(stateCount) { state ->
        if (state == 0 || chords.isEmpty()) emptyList() else {
            val source = chords[state - 1]
            chords.indices.filter { it != state - 1 && chords[it].rootPitchClass == source.rootPitchClass }.map { index ->
                val from = source.pitchClasses.toSet()
                val to = chords[index].pitchClasses.toSet()
                val distance = ((from - to).size + (to - from).size).toDouble() / (from + to).size
                (index + 1) to CHORD_TRANSITION * distance
            }
        }
    }
    val backPointers = Array(frameCount) { ShortArray(stateCount) }
    var previous = emissionAt(0)
    if (chordStarts.isNotEmpty() && !chordStarts[0]) {
        for (state in 1 until stateCount) previous[state] = Double.NEGATIVE_INFINITY
    }
    if (baselineStates.isNotEmpty()) previous.indices.forEach { state ->
        if (state != baselineStates[0]) previous[state] -= MIN_SCORE_MARGIN
    }
    var previousInstantState = previous.indices.maxBy(previous::get)
    for (frameIndex in 1 until frameCount) {
        val emissions = emissionAt(frameIndex)
        val instantState = emissions.indices.maxBy(emissions::get)
        val transitionScale = (1.0 - ONSET_TRANSITION_DISCOUNT * frames[frameIndex].onsetStrength)
            .coerceIn(MIN_TRANSITION_SCALE, 1.0)
        val current = DoubleArray(stateCount)
        var bestChord = 1
        var secondChord = -1
        for (state in 2 until stateCount) {
            if (previous[state] > previous[bestChord]) {
                secondChord = bestChord
                bestChord = state
            } else if (secondChord < 0 || previous[state] > previous[secondChord]) {
                secondChord = state
            }
        }

        val noChordPenalty = NO_CHORD_TRANSITION * transitionScale
        val chordPenalty = CHORD_TRANSITION * transitionScale
        var bestPrevious = 0
        var bestScore = previous[0]
        val chordToNoChord = previous[bestChord] - noChordPenalty
        if (chordToNoChord > bestScore) {
            bestPrevious = bestChord
            bestScore = chordToNoChord
        }
        current[0] = bestScore + emissions[0]
        backPointers[frameIndex][0] = bestPrevious.toShort()

        for (state in 1 until stateCount) {
            val deviation = baselineStates.isNotEmpty() && state != baselineStates[frameIndex]
            val entryPenalty = if (deviation) MIN_SCORE_MARGIN else 0.0
            val stayPenalty = if (deviation && state == baselineStates[frameIndex - 1]) MIN_SCORE_MARGIN else 0.0
            var bestPrevious = state
            var bestScore = previous[state] - stayPenalty
            val noChordToChord = if (chordStarts.isNotEmpty() && !chordStarts[frameIndex]) {
                Double.NEGATIVE_INFINITY
            } else previous[0] - noChordPenalty - entryPenalty
            if (noChordToChord > bestScore) {
                bestPrevious = 0
                bestScore = noChordToChord
            }
            val otherChord = if (bestChord == state) secondChord else bestChord
            if (otherChord >= 0 && previous[otherChord] - chordPenalty - entryPenalty > bestScore) {
                bestPrevious = otherChord
                bestScore = previous[otherChord] - chordPenalty - entryPenalty
            }
            for ((candidate, cost) in qualityTransitions[state]) {
                if (previousInstantState == 0 || instantState == 0 ||
                    chords[state - 1].rootPitchClass != chords[previousInstantState - 1].rootPitchClass ||
                    chords[state - 1].rootPitchClass != chords[instantState - 1].rootPitchClass
                ) continue
                val score = previous[candidate] - cost * transitionScale - entryPenalty
                if (score > bestScore) {
                    bestPrevious = candidate
                    bestScore = score
                }
            }
            current[state] = bestScore + emissions[state]
            backPointers[frameIndex][state] = bestPrevious.toShort()
        }
        previous = current
        previousInstantState = instantState
    }
    val states = IntArray(frameCount)
    states[states.lastIndex] = previous.indices.maxBy(previous::get)
    for (frameIndex in states.lastIndex downTo 1) {
        states[frameIndex - 1] = backPointers[frameIndex][states[frameIndex]].toInt()
    }
    return states
}

private fun mergeChordGaps(events: List<ChordEvent>): List<ChordEvent> = buildList {
    events.forEach { event ->
        val previous = lastOrNull()
        if (previous != null && previous.chord == event.chord && event.startMillis - previous.endMillis <= MAX_BRIDGE_GAP_MILLIS) {
            val combinedDuration = previous.durationMillis + event.durationMillis
            this[lastIndex] = previous.copy(
                endMillis = event.endMillis,
                confidence = (
                    previous.confidence * previous.durationMillis + event.confidence * event.durationMillis
                    ) / combinedDuration,
            )
        } else {
            add(event)
        }
    }
}

private const val PITCH_CLASS_COUNT = 12
private const val MIN_CHROMA_NORM = 1e-9
private const val MIN_TEMPLATE_SCORE = 0.72
private const val MIN_SCORE_MARGIN = 0.025
private const val MIN_EVENT_MILLIS = 200L
private const val MIN_EVENT_CONFIDENCE = 0.18
private const val MAX_EVENT_SPECTRAL_FLATNESS = 0.82
private const val MAX_BRIDGE_GAP_MILLIS = 100L
private const val NO_CHORD_BASE = 0.05
private const val NO_CHORD_TONAL_WEIGHT = 0.12
private const val NO_CHORD_TRANSITION = 0.08
private const val CHORD_TRANSITION = 0.18
private const val IN_CHORD_WEIGHT = 0.60
private const val MINIMUM_NOTE_WEIGHT = 0.15
private const val BASS_ROOT_WEIGHT = 0.10
private const val OUT_OF_CHORD_WEIGHT = 0.35
private const val EXTENSION_BONUS = 0.15
private const val MIN_DEFINING_SALIENCE = 0.18f
private const val MIN_CHORD_NOTE_RATIO = 0.10
private const val DEFINING_OUTSIDE_RATIO = 1.6f
private const val MIN_INVERSION_SALIENCE = 0.10f
private const val INVERSION_ROOT_RATIO = 1.2f
private const val MIN_INVERSION_FRAMES = 2
private const val INVALID_EMISSION = -1.0
private const val MIN_TONAL_STRENGTH = 0.05f
private const val CONTEXT_TIE_MARGIN = 0.04
private const val CONTEXT_TIE_WEIGHT = 0.04
private const val ONSET_TRANSITION_DISCOUNT = 0.85
private const val MIN_TRANSITION_SCALE = 0.15
private const val MAX_ANALYSIS_SECONDS = 30 * 60

private val AMBIGUOUS_PITCH_CLASS_SETS = instructionalChordQualities.flatMap { quality ->
    List(PITCH_CLASS_COUNT) { root -> Chord(root, quality).pitchClasses }
}.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

private val DEFINING_INTERVALS = mapOf(
    ChordQuality.MAJOR to emptySet(),
    ChordQuality.MINOR to emptySet(),
    ChordQuality.SUSPENDED_SECOND to emptySet(),
    ChordQuality.SUSPENDED_FOURTH to setOf(5),
    ChordQuality.DIMINISHED to setOf(6),
    ChordQuality.AUGMENTED to setOf(8),
    ChordQuality.MAJOR_SIXTH to setOf(9),
    ChordQuality.MINOR_SIXTH to setOf(9),
    ChordQuality.DOMINANT_SEVENTH to setOf(10),
    ChordQuality.MAJOR_SEVENTH to setOf(11),
    ChordQuality.MINOR_SEVENTH to setOf(10),
    ChordQuality.HALF_DIMINISHED_SEVENTH to setOf(6, 10),
    ChordQuality.ADD_NINTH to setOf(2),
    ChordQuality.MINOR_ADD_NINTH to setOf(2),
    ChordQuality.POWER to emptySet(),
)

private val QUALITY_PRIOR_PENALTY = ChordQuality.entries.associateWith { quality ->
    when (quality) {
        ChordQuality.MAJOR,
        ChordQuality.MINOR,
        ChordQuality.SUSPENDED_SECOND,
        ChordQuality.DOMINANT_SEVENTH,
        ChordQuality.POWER,
        -> 0.0

        else -> 0.10
    }
}

private val BONUS_INTERVALS = mapOf(
    ChordQuality.MAJOR to emptySet(),
    ChordQuality.MINOR to emptySet(),
    ChordQuality.SUSPENDED_SECOND to emptySet(),
    ChordQuality.SUSPENDED_FOURTH to emptySet(),
    ChordQuality.DIMINISHED to emptySet(),
    ChordQuality.AUGMENTED to emptySet(),
    ChordQuality.MAJOR_SIXTH to setOf(9),
    ChordQuality.MINOR_SIXTH to setOf(9),
    ChordQuality.DOMINANT_SEVENTH to setOf(10),
    ChordQuality.MAJOR_SEVENTH to setOf(11),
    ChordQuality.MINOR_SEVENTH to setOf(10),
    ChordQuality.HALF_DIMINISHED_SEVENTH to setOf(6, 10),
    ChordQuality.ADD_NINTH to setOf(2),
    ChordQuality.MINOR_ADD_NINTH to setOf(2),
    ChordQuality.POWER to emptySet(),
)

private val POWER_TEMPLATES = List(PITCH_CLASS_COUNT) { root -> ChordTemplate(Chord(root, ChordQuality.POWER)) }

private val INSTRUCTIONAL_TEMPLATES = instructionalChordQualities.flatMap { quality ->
    List(PITCH_CLASS_COUNT) { root -> ChordTemplate(Chord(root, quality)) }
}

private val INSTRUCTIONAL_TEMPLATES_BY_ROOT = List(PITCH_CLASS_COUNT) { root ->
    INSTRUCTIONAL_TEMPLATES.filter { it.root == root }
}

private fun templateBank(chords: List<ChordTemplate>): IntArray = IntArray(chords.size * 4).also { bank ->
    chords.forEachIndexed { index, chord ->
        bank[4 * index] = chord.root
        bank[4 * index + 1] = chord.mask
        bank[4 * index + 2] = pitchClassMask(chord.bonus::contains)
        bank[4 * index + 3] = (chord.penalty * 1000).toInt()
    }
}

private val POWER_BANK = templateBank(POWER_TEMPLATES)
private val INSTRUCTIONAL_BANK = templateBank(INSTRUCTIONAL_TEMPLATES)
