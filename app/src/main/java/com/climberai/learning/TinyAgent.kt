package com.climberai.learning

import android.content.Context
import android.util.Base64
import com.climberai.vision.FrameEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

data class AgentStats(
    val experiences: Int,
    val updates: Long,
    val totalReward: Float
)

/**
 * A tiny on-device linear action-value model.
 *
 * This is intentionally a starter learner, not a pretrained game-playing model.
 * The user supplies reward feedback from the notification (+1 for progress,
 * -1 for a fall/bad move). Weights and experiences remain in app-private storage.
 */
class TinyAgent private constructor(context: Context) {
    companion object {
        private const val PREFS = "climber_model"
        private const val WEIGHTS_KEY = "weights_v1"
        private const val UPDATES_KEY = "updates"
        private const val REWARD_KEY = "total_reward"
        private const val ACTIONS = 8
        private const val INPUTS = FrameEncoder.FEATURE_COUNT + 1 // plus bias
        private const val LEARNING_RATE = 0.025f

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
    private val weights = FloatArray(ACTIONS * INPUTS)
    private var latestState: FloatArray? = null
    private var previousState: FloatArray? = null
    private var previousAction: Int = -1

    init {
        loadWeights()
    }

    @Synchronized
    fun chooseAction(frameFeatures: FloatArray): Int {
        val state = FloatArray(INPUTS)
        for (i in 0 until FrameEncoder.FEATURE_COUNT) {
            state[i] = frameFeatures.getOrElse(i) { 0f }.coerceIn(-1f, 1f)
        }
        state[INPUTS - 1] = 1f
        latestState = state

        val updates = prefs.getLong(UPDATES_KEY, 0L)
        val epsilon = (0.30f - updates / 10000f).coerceIn(0.10f, 0.30f)
        val action = if (Random.nextFloat() < epsilon) {
            Random.nextInt(ACTIONS)
        } else {
            var bestAction = 0
            var bestValue = Float.NEGATIVE_INFINITY
            for (a in 0 until ACTIONS) {
                var value = 0f
                val offset = a * INPUTS
                for (i in 0 until INPUTS) value += weights[offset + i] * state[i]
                if (value > bestValue) {
                    bestValue = value
                    bestAction = a
                }
            }
            bestAction
        }

        previousState = state.copyOf()
        previousAction = action
        return action
    }

    @Synchronized
    fun giveReward(reward: Float) {
        val state = previousState ?: return
        val action = previousAction
        if (action !in 0 until ACTIONS) return

        val offset = action * INPUTS
        for (i in 0 until INPUTS) {
            weights[offset + i] = (weights[offset + i] + LEARNING_RATE * reward * state[i])
                .coerceIn(-3f, 3f)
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
        previousAction = -1
    }

    @Synchronized
    fun getStats(): AgentStats = AgentStats(
        experiences = store.count(),
        updates = prefs.getLong(UPDATES_KEY, 0L),
        totalReward = prefs.getFloat(REWARD_KEY, 0f)
    )

    private fun loadWeights() {
        val encoded = prefs.getString(WEIGHTS_KEY, null) ?: return
        try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = minOf(weights.size, bytes.size / 4)
            for (i in 0 until count) weights[i] = buffer.float
        } catch (_: Exception) {
            // A corrupt or old model is ignored; a fresh small model is used.
        }
    }

    private fun encodeWeights(): String {
        val buffer = ByteBuffer.allocate(weights.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (weight in weights) buffer.putFloat(weight)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }
}
