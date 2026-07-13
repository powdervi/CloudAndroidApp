package necom.eduvn.cloudfolder.util

import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import necom.eduvn.cloudfolder.R

object AnimationUtils {
    
    /**
     * Apply fall down animation to RecyclerView items
     */
    fun setFallDownAnimation(recyclerView: RecyclerView) {
        val context = recyclerView.context
        val controller = AnimationUtils.loadLayoutAnimation(
            context,
            R.anim.layout_animation_fall_down
        )
        recyclerView.layoutAnimation = controller
    }
    
    /**
     * Apply slide from right animation to RecyclerView items
     */
    fun setSlideFromRightAnimation(recyclerView: RecyclerView) {
        val context = recyclerView.context
        val controller = AnimationUtils.loadLayoutAnimation(
            context,
            R.anim.layout_animation_slide_from_right
        )
        recyclerView.layoutAnimation = controller
    }
    
    /**
     * Animate FAB appearance with scale and bounce
     */
    fun animateFab(view: View, delay: Long = 300) {
        view.apply {
            scaleX = 0f
            scaleY = 0f
            alpha = 0f
            postDelayed({
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(400)
                    .setInterpolator(android.view.animation.OvershootInterpolator())
                    .start()
            }, delay)
        }
    }
    
    /**
     * Pulse animation for views
     */
    fun pulseAnimation(view: View) {
        view.animate()
            .scaleX(1.05f)
            .scaleY(1.05f)
            .setDuration(100)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(100)
                    .start()
            }
            .start()
    }
    
    /**
     * Slide in from bottom animation
     */
    fun slideInFromBottom(view: View) {
        view.translationY = view.height.toFloat()
        view.alpha = 0f
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(400)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }
    
    /**
     * Fade in animation
     */
    fun fadeIn(view: View, duration: Long = 300) {
        view.alpha = 0f
        view.animate()
            .alpha(1f)
            .setDuration(duration)
            .start()
    }
    
    /**
     * Scale bounce animation
     */
    fun scaleBounce(view: View) {
        view.animate()
            .scaleX(0.9f)
            .scaleY(0.9f)
            .setDuration(100)
            .withEndAction {
                view.animate()
                    .scaleX(1.1f)
                    .scaleY(1.1f)
                    .setDuration(100)
                    .withEndAction {
                        view.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(100)
                            .start()
                    }
                    .start()
            }
            .start()
    }
}


