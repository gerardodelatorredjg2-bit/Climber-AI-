package com.climberai.learning

import android.content.Context
import android.util.Base64
import com.climberai.vision.FrameEncoder
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import kotlin.math.exp
import kotlin.math.tanh
import kotlin.random.Random

data class AgentStats(
    val experiences: Int,
    val updates: Long,
    val totalReward: Float
)

/**
 * Compact on-device policy: spatial + temporal visual features -> hidden layer -> 8 gestures.
 * Feedback is assigned to a short recent trajectory rather than only the latest tap.
 */
class TinyAgent private constructor(context: Context) {
    companion object {
        // Start a clean learning generation. The previous versions could train on gestures
        // that were never sent, so their model and memory are left untouched but not reused.
        private const val PREFS = "climber_model_v4"
        private const val WEIGHTS_KEY = "neural_weights_v4"
        private const val INTERMEDIATE_WEIGHTS_KEY = "neural_weights_v2"
        private const val LEGACY_WEIGHTS_KEY = "neural_weights_v1"
        private const val UPDATES_KEY = "updates_v4"
        private const val REWARD_KEY = "total_reward_v4"
        private const val INPUTS = FrameEncoder.FEATURE_COUNT
        private const val HIDDEN = 24
        private const val ACTIONS = 8
        private const val W1_SIZE = HIDDEN * INPUTS
        private const val B1_OFFSET = W1_SIZE
        private const val W2_OFFSET = B1_OFFSET + HIDDEN
        private const val B2_OFFSET = W2_OFFSET + ACTIONS * HIDDEN
        private const val PARAMS = B2_OFFSET + ACTIONS
        private const val LEARNING_RATE = 0.0025f
        private const val TRAJECTORY_LIMIT = 24

        @Volatile private var instance: TinyAgent? = null

        fun initialize(context: Context): TinyAgent {
            return instance ?: synchronized(this) {
                instance ?: TinyAgent(context.applicationContext).also { instance = it }
            }
        }

        fun reward(context: Context, amount: Float) = initialize(context).giveReward(amount)
        fun commitPendingDecision(context: Context) = initialize(context).commitPendingDecision()
        fun discardPendingDecision(context: Context) = initialize(context).discardPendingDecision()
        fun stats(context: Context): AgentStats = initialize(context).getStats()
        fun exportBackup(context: Context): String = initialize(context).exportBackupJson()
        fun importBackup(context: Context, json: String) = initialize(context).importBackupJson(json)
    }

    private data class Decision(
        val state: FloatArray,
        val hidden: FloatArray,
        val probabilities: FloatArray,
        val action: Int
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val store = ExperienceStore(appContext)
    private val weights = FloatArray(PARAMS)
    private val trajectory = ArrayDeque<Decision>()
    private var pendingDecision: Decision? = null

    init {
        if (!loadWeights()) {
            initializeWeights()
            migrateIntermediateWeights()
            migrateLegacyWeights()
            saveWeights()
        }
    }

    @Synchronized
    fun chooseAction(frameFeatures: FloatArray): Int {
        val state = FloatArray(INPUTS) { i ->
            frameFeatures.getOrElse(i) { 0f }.coerceIn(-1f, 1f)
        }
        val hidden = FloatArray(HIDDEN)
        for (h in 0 until HIDDEN) {
            var sum = weights[B1_OFFSET + h]
            val offset = h * INPUTS
            for (i in 0 until INPUTS) sum += weights[offset + i] * state[i]
            hidden[h] = tanh(sum.toDouble()).toFloat()
        }

        val memoryBias = store.actionBias(state)
        val logits = FloatArray(ACTIONS)
        var maxLogit = Float.NEGATIVE_INFINITY
        for (a in 0 until ACTIONS) {
            var value = weights[B2_OFFSET + a]
            val offset = W2_OFFSET + a * HIDDEN
            for (h in 0 until HIDDEN) value += weights[offset + h] * hidden[h]
            logits[a] = value + memoryBias[a]
            if (value > maxLogit) maxLogit = value
        }

        val probabilities = FloatArray(ACTIONS)
        var total = 0f
        for (a in 0 until ACTIONS) {
            probabilities[a] = exp((logits[a] - maxLogit).coerceIn(-20f, 20f))
            total += probabilities[a]
        }
        if (total > 0f) for (a in 0 until ACTIONS) probabilities[a] /= total
        else for (a in 0 until ACTIONS) probabilities[a] = 1f / ACTIONS

        // Keep some exploration, but bias sampling toward actions with better learned scores.
        val draw = Random.nextFloat()
        var cumulative = 0f
        var action = ACTIONS - 1
        for (a in 0 until ACTIONS) {
            cumulative += probabilities[a]
            if (draw <= cumulative) {
                action = a
                break
            }
        }

        // Do not train on a choice until AccessibilityService confirms the gesture completed.
        pendingDecision = Decision(state, hidden, probabilities, action)
        return action
    }

    @Synchronized
    fun commitPendingDecision() {
        val completed = pendingDecision ?: return
        pendingDecision = null
        trajectory.addLast(completed)
        while (trajectory.size > TRAJECTORY_LIMIT) trajectory.removeFirst()
    }

    @Synchronized
    fun discardPendingDecision() {
        pendingDecision = null
    }

    @Synchronized
    fun giveReward(reward: Float) {
        if (trajectory.isEmpty()) return
        val boundedReward = reward.coerceIn(-1f, 1f)
        var discount = 1f
        val recent = trajectory.toList().asReversed()
        for (decision in recent) {
            updateFromDecision(decision, boundedReward * discount)
            store.add(decision.state, decision.action, boundedReward * discount)
            discount *= 0.82f
        }
        trajectory.clear()

        val newUpdates = prefs.getLong(UPDATES_KEY, 0L) + recent.size
        val newTotal = prefs.getFloat(REWARD_KEY, 0f) + boundedReward
        prefs.edit()
            .putString(WEIGHTS_KEY, encodeWeights())
            .putLong(UPDATES_KEY, newUpdates)
            .putFloat(REWARD_KEY, newTotal)
            .apply()
    }

    private fun updateFromDecision(decision: Decision, reward: Float) {
        val outputDelta = FloatArray(ACTIONS) { a ->
            ((if (a == decision.action) 1f else 0f) - decision.probabilities[a]) * reward
        }
        val hiddenDelta = FloatArray(HIDDEN)
        for (h in 0 until HIDDEN) {
            var sum = 0f
            for (a in 0 until ACTIONS) {
                sum += outputDelta[a] * weights[W2_OFFSET + a * HIDDEN + h]
            }
            hiddenDelta[h] = sum * (1f - decision.hidden[h] * decision.hidden[h])
        }

        for (a in 0 until ACTIONS) {
            val offset = W2_OFFSET + a * HIDDEN
            for (h in 0 until HIDDEN) {
                weights[offset + h] = clamp(weights[offset + h] + LEARNING_RATE * outputDelta[a] * decision.hidden[h])
            }
            weights[B2_OFFSET + a] = clamp(weights[B2_OFFSET + a] + LEARNING_RATE * outputDelta[a])
        }
        for (h in 0 until HIDDEN) {
            val offset = h * INPUTS
            for (i in 0 until INPUTS) {
                weights[offset + i] = clamp(weights[offset + i] + LEARNING_RATE * hiddenDelta[h] * decision.state[i])
            }
            weights[B1_OFFSET + h] = clamp(weights[B1_OFFSET + h] + LEARNING_RATE * hiddenDelta[h])
        }
    }

    @Synchronized
    fun getStats(): AgentStats = AgentStats(
        experiences = store.count(),
        updates = prefs.getLong(UPDATES_KEY, 0L),
        totalReward = prefs.getFloat(REWARD_KEY, 0f)
    )

    @Synchronized
    fun exportBackupJson(): String {
        val model = JSONArray()
        for (weight in weights) model.put(weight.toDouble())
        return JSONObject()
            .put("format", "climber-ai-backup")
            .put("schema", 3)
            .put("featureCount", INPUTS)
            .put("hiddenUnits", HIDDEN)
            .put("actions", ACTIONS)
            .put("weights", model)
            .put("updates", prefs.getLong(UPDATES_KEY, 0L))
            .put("totalReward", prefs.getFloat(REWARD_KEY, 0f).toDouble())
            .put("experiences", store.exportJson())
            .toString()
    }

    @Synchronized
    fun importBackupJson(json: String) {
        val root = JSONObject(json)
        require(root.getString("format") == "climber-ai-backup") { "Este archivo no es una copia de Climber AI." }
        require(root.getInt("schema") == 3) { "Versión de copia no compatible." }
        require(root.getInt("featureCount") == INPUTS && root.getInt("hiddenUnits") == HIDDEN &&
            root.getInt("actions") == ACTIONS) { "La arquitectura de esta copia no coincide con esta versión." }

        val values = root.getJSONArray("weights")
        require(values.length() == PARAMS) { "La copia tiene pesos incompletos." }
        val imported = FloatArray(PARAMS) { i ->
            values.getDouble(i).toFloat().also { require(it.isFinite()) { "Peso inválido en la copia." } }
                .coerceIn(-2.5f, 2.5f)
        }
        val experiences = root.getJSONArray("experiences")
        store.replaceFromJson(experiences)
        for (i in weights.indices) weights[i] = imported[i]
        trajectory.clear()
        prefs.edit()
            .putString(WEIGHTS_KEY, encodeWeights())
            .putLong(UPDATES_KEY, root.optLong("updates", 0L).coerceAtLeast(0L))
            .putFloat(REWARD_KEY, root.optDouble("totalReward", 0.0).toFloat())
            .apply()
    }

    private fun initializeWeights() {
        for (i in 0 until W1_SIZE) weights[i] = (Random.nextFloat() * 2f - 1f) * 0.045f
        for (i in W2_OFFSET until B2_OFFSET) weights[i] = (Random.nextFloat() * 2f - 1f) * 0.10f
    }

    private fun clamp(value: Float) = value.coerceIn(-2.5f, 2.5f)

    private fun loadWeights(): Boolean {
        val encoded = prefs.getString(WEIGHTS_KEY, null) ?: return false
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            if (bytes.size != PARAMS * 4) return false
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in weights.indices) weights[i] = buffer.float
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun migrateIntermediateWeights() {
        val encoded = prefs.getString(INTERMEDIATE_WEIGHTS_KEY, null) ?: return
        try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val oldInputs = 864
            val oldHidden = 24
            val oldW1 = oldInputs * oldHidden
            val oldB1 = oldW1
            val oldW2 = oldB1 + oldHidden
            val oldB2 = oldW2 + ACTIONS * oldHidden
            if (bytes.size != (oldB2 + ACTIONS) * 4) return
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val old = FloatArray(oldB2 + ACTIONS) { buffer.float }
            for (h in 0 until oldHidden) {
                for (i in 0 until oldInputs) weights[h * INPUTS + i] = old[h * oldInputs + i]
                weights[B1_OFFSET + h] = old[oldB1 + h]
            }
            for (a in 0 until ACTIONS) {
                for (h in 0 until oldHidden) weights[W2_OFFSET + a * HIDDEN + h] = old[oldW2 + a * oldHidden + h]
                weights[B2_OFFSET + a] = old[oldB2 + a]
            }
        } catch (_: Exception) {
            // Keep fresh initialization if an intermediate model is corrupt.
        }
    }

    private fun migrateLegacyWeights() {
        if (prefs.getString(INTERMEDIATE_WEIGHTS_KEY, null) != null) return
        val encoded = prefs.getString(LEGACY_WEIGHTS_KEY, null) ?: return
        try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val old = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val oldInputs = 96
            val oldHidden = 16
            val oldW1Size = oldInputs * oldHidden
            val oldB1 = oldW1Size
            val oldW2 = oldB1 + oldHidden
            val oldB2 = oldW2 + ACTIONS * oldHidden
            if (bytes.size < (oldB2 + ACTIONS) * 4) return
            val oldValues = FloatArray(oldB2 + ACTIONS) { old.float }
            for (h in 0 until oldHidden) {
                for (i in 0 until oldInputs) weights[h * INPUTS + i] = oldValues[h * oldInputs + i]
                weights[B1_OFFSET + h] = oldValues[oldB1 + h]
            }
            for (a in 0 until ACTIONS) {
                for (h in 0 until oldHidden) {
                    weights[W2_OFFSET + a * HIDDEN + h] = oldValues[oldW2 + a * oldHidden + h]
                }
                weights[B2_OFFSET + a] = oldValues[oldB2 + a]
            }
        } catch (_: Exception) {
            // Keep the fresh initialization if an older model is corrupt.
        }
    }

    private fun encodeWeights(): String {
        val buffer = ByteBuffer.allocate(weights.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (weight in weights) buffer.putFloat(weight)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    private fun saveWeights() {
        prefs.edit().putString(WEIGHTS_KEY, encodeWeights()).apply()
    }
}
