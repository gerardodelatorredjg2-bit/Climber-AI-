package com.climberai.learning

import android.content.Context
import android.util.Base64
import com.climberai.vision.FrameEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.math.exp
import kotlin.math.tanh

data class AgentStats(
    val experiences: Int,
    val updates: Long,
    val totalReward: Float
)

/**
 * Small neural policy that runs entirely on the phone:
 * 96 grayscale inputs -> 16 tanh neurons -> 8 gesture choices.
 *
 * Notification feedback (+1 for progress, -1 for a fall/bad move) applies a
 * REINFORCE-style policy update. This is a learning prototype, not pretrained.
 */
class TinyAgent private constructor(context: Context) {
    companion object {
        private const val PREFS = "climber_model"
        private const val WEIGHTS_KEY = "neural_weights_v1"
        private const val UPDATES_KEY = "updates"
        private const val REWARD_KEY = "total_reward"
        private const val INPUTS = FrameEncoder.FEATURE_COUNT
        private const val HIDDEN = 16
        private const val ACTIONS = 8
        private const val W1_SIZE = HIDDEN * INPUTS
        private const val B1_OFFSET = W1_SIZE
        private const val W2_OFFSET = B1_OFFSET + HIDDEN
        private const val B2_OFFSET = W2_OFFSET + ACTIONS * HIDDEN
        private const val PARAMS = B2_OFFSET + ACTIONS
        private const val LEARNING_RATE = 0.008f

        @Volatile private var instance: TinyAgent? = null

        fun initialize(context: Context): TinyAgent {
            return instance ?: synchronized(this) {
                instance ?: TinyAgent(context.applicationContext).also { instance = it }
            }
        }

        fun reward(context: Context, amount: Float) = initialize(context).giveReward(amount)
        fun stats(context: Context): AgentStats = initialize(context).getStats()
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val store = ExperienceStore(appContext)
    private val weights = FloatArray(PARAMS)
    private var previousState: FloatArray? = null
    private var previousHidden: FloatArray? = null
    private var previousProbabilities: FloatArray? = null
    private var previousAction: Int = -1

    init {
        loadWeights()
        if (prefs.getString(WEIGHTS_KEY, null) == null) initializeWeights()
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

        val logits = FloatArray(ACTIONS)
        var maxLogit = Float.NEGATIVE_INFINITY
        for (a in 0 until ACTIONS) {
            var value = weights[B2_OFFSET + a]
            val offset = W2_OFFSET + a * HIDDEN
            for (h in 0 until HIDDEN) value += weights[offset + h] * hidden[h]
            logits[a] = value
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

        // Sample the policy instead of always taking its top action, so it explores.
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

        previousState = state
        previousHidden = hidden
        previousProbabilities = probabilities
        previousAction = action
        return action
    }

    @Synchronized
    fun giveReward(reward: Float) {
        val state = previousState ?: return
        val hidden = previousHidden ?: return
        val probabilities = previousProbabilities ?: return
        val action = previousAction
        if (action !in 0 until ACTIONS) return

        // Gradient of log(policy(action | image)) multiplied by the reward.
        val outputDelta = FloatArray(ACTIONS) { a ->
            ((if (a == action) 1f else 0f) - probabilities[a]) * reward
        }
        val hiddenDelta = FloatArray(HIDDEN)
        for (h in 0 until HIDDEN) {
            var sum = 0f
            for (a in 0 until ACTIONS) {
                sum += outputDelta[a] * weights[W2_OFFSET + a * HIDDEN + h]
            }
            hiddenDelta[h] = sum * (1f - hidden[h] * hidden[h])
        }

        for (a in 0 until ACTIONS) {
            val offset = W2_OFFSET + a * HIDDEN
            for (h in 0 until HIDDEN) {
                weights[offset + h] = clamp(weights[offset + h] + LEARNING_RATE * outputDelta[a] * hidden[h])
            }
            weights[B2_OFFSET + a] = clamp(weights[B2_OFFSET + a] + LEARNING_RATE * outputDelta[a])
        }
        for (h in 0 until HIDDEN) {
            val offset = h * INPUTS
            for (i in 0 until INPUTS) {
                weights[offset + i] = clamp(weights[offset + i] + LEARNING_RATE * hiddenDelta[h] * state[i])
            }
            weights[B1_OFFSET + h] = clamp(weights[B1_OFFSET + h] + LEARNING_RATE * hiddenDelta[h])
        }

        store.add(state, action, reward)
        val newUpdates = prefs.getLong(UPDATES_KEY, 0L) + 1L
        val newTotal = prefs.getFloat(REWARD_KEY, 0f) + reward
        prefs.edit()
            .putString(WEIGHTS_KEY, encodeWeights())
            .putLong(UPDATES_KEY, newUpdates)
            .putFloat(REWARD_KEY, newTotal)
            .apply()

        previousState = null
        previousHidden = null
        previousProbabilities = null
        previousAction = -1
    }

    @Synchronized
    fun getStats(): AgentStats = AgentStats(
        experiences = store.count(),
        updates = prefs.getLong(UPDATES_KEY, 0L),
        totalReward = prefs.getFloat(REWARD_KEY, 0f)
    )

    private fun initializeWeights() {
        val scale1 = 0.12f
        val scale2 = 0.10f
        for (i in 0 until W1_SIZE) weights[i] = (Random.nextFloat() * 2f - 1f) * scale1
        for (i in W2_OFFSET until B2_OFFSET) weights[i] = (Random.nextFloat() * 2f - 1f) * scale2
    }

    private fun clamp(value: Float) = value.coerceIn(-2.5f, 2.5f)

    private fun loadWeights() {
        val encoded = prefs.getString(WEIGHTS_KEY, null) ?: return
        try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = minOf(weights.size, bytes.size / 4)
            for (i in 0 until count) weights[i] = buffer.float
        } catch (_: Exception) {
            initializeWeights()
        }
    }

    private fun encodeWeights(): String {
        val buffer = ByteBuffer.allocate(weights.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (weight in weights) buffer.putFloat(weight)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }
}
