package cn.edu.usst.jwgl.ui.sandbox

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.ModuleGapProgress

/**
 * 选课沙盘学分缺口三色分段进度卡片（已修 / 在修 / 拟选-超选）与图例共享构建器
 */
object SandboxGapCardViewHelper {

    fun createLegendRow(ctx: Context): LinearLayout {
        val density = ctx.resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * density).toInt(), (2 * density).toInt(), (4 * density).toInt(), (6 * density).toInt())
        }
        val items = listOf(
            "已修" to R.color.grade_green_text,
            "在修" to R.color.grade_blue_text,
            "拟选" to R.color.primary,
            "超选" to R.color.grade_orange_text
        )
        items.forEachIndexed { idx, (label, colorRes) ->
            val dot = View(ctx).apply {
                val sz = (7 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginStart = if (idx == 0) 0 else (10 * density).toInt()
                    marginEnd = (4 * density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(ctx, colorRes))
                }
            }
            val tv = TextView(ctx).apply {
                text = label
                textSize = 11f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
            row.addView(dot)
            row.addView(tv)
        }
        return row
    }

    fun createGapCardView(
        ctx: Context,
        gap: ModuleGapProgress,
        @ColorRes cardBgColorRes: Int = R.color.surface,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val density = ctx.resources.displayMetrics.density
        val cat = gap.category

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_badge_rounded)
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, cardBgColorRes))
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (7 * density).toInt()
            }
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }

        // 顶行：语义标题 + （非自主选课标签） + 状态胶囊
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * density).toInt()
            }
        }

        leftWrap.addView(TextView(ctx).apply {
            text = gap.displayTitle.ifBlank { cat.name }
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        if (!gap.isSelectablePool) {
            leftWrap.addView(TextView(ctx).apply {
                text = "固定/实践"
                textSize = 10f
                setBackgroundResource(R.drawable.bg_badge_rounded)
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
                setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
                setPadding((6 * density).toInt(), (1.5f * density).toInt(), (6 * density).toInt(), (1.5f * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * density).toInt() }
            })
        }

        val (pillText, pillBgRes, pillFgRes) = when {
            gap.isOverSelected -> Triple(
                "超选 ${"%.1f".format(gap.excessCredits)} 分",
                R.color.grade_orange_bg,
                R.color.grade_orange_text
            )
            gap.isSatisfied -> Triple(
                "✓ 缺口已满",
                R.color.grade_green_bg,
                R.color.grade_green_text
            )
            gap.isSelectablePool && onClick != null -> Triple(
                "还差 ${"%.1f".format(gap.remainingGapCredits)} 分 ›",
                R.color.primary_container,
                R.color.on_primary_container
            )
            else -> Triple(
                "还差 ${"%.1f".format(gap.remainingGapCredits)} 分",
                R.color.surface_container,
                R.color.text_secondary
            )
        }

        val statusPill = TextView(ctx).apply {
            text = pillText
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_badge_rounded)
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, pillBgRes))
            setTextColor(ContextCompat.getColor(ctx, pillFgRes))
            setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
        }

        topRow.addView(leftWrap)
        topRow.addView(statusPill)
        card.addView(topRow)

        // 中行：三色分段堆叠进度条
        val bar = SegmentedCreditBarView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (7 * density).toInt()
            ).apply {
                topMargin = (7 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
            setValues(
                required = cat.required,
                earned = cat.earned,
                inProgress = gap.inProgressCredits,
                sandboxAdded = gap.sandboxAddedCredits,
                isOverSelected = gap.isOverSelected
            )
        }
        card.addView(bar)

        // 底行：非零分段明细 + 总需学分
        val bottomRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val parts = mutableListOf<String>()
        if (cat.earned > 0.01) parts.add("已修 ${"%.1f".format(cat.earned)}")
        if (gap.inProgressCredits > 0.01) parts.add("在修 ${"%.1f".format(gap.inProgressCredits)}")
        if (gap.sandboxAddedCredits > 0.01) parts.add("拟选 ${"%.1f".format(gap.sandboxAddedCredits)}")
        val breakdownText = if (parts.isEmpty()) "暂未修读" else parts.joinToString(" · ")

        bottomRow.addView(TextView(ctx).apply {
            text = breakdownText
            textSize = 11f
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        bottomRow.addView(TextView(ctx).apply {
            text = "共需 ${"%.1f".format(cat.required)} 分"
            textSize = 11f
            setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
        })
        card.addView(bottomRow)

        return card
    }
}

/**
 * 轻量圆角三段式学分进度条（绿=已修、蓝=在修、主题红/橙=拟选/超选）
 */
class SegmentedCreditBarView(context: Context) : View(context) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.surface_container_high)
    }
    private val earnedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.grade_green_text)
    }
    private val inProgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.grade_blue_text)
    }
    private val sandboxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.primary)
    }

    private var required: Double = 0.0
    private var earned: Double = 0.0
    private var inProgress: Double = 0.0
    private var sandboxAdded: Double = 0.0
    private var isOverSelected: Boolean = false

    private val clipPath = Path()
    private val rectF = RectF()

    fun setValues(
        required: Double,
        earned: Double,
        inProgress: Double,
        sandboxAdded: Double,
        isOverSelected: Boolean
    ) {
        this.required = required
        this.earned = earned
        this.inProgress = inProgress
        this.sandboxAdded = sandboxAdded
        this.isOverSelected = isOverSelected
        sandboxPaint.color = ContextCompat.getColor(
            context,
            if (isOverSelected) R.color.grade_orange_text else R.color.primary
        )
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        val saveCount = canvas.save()
        clipPath.reset()
        rectF.set(0f, 0f, w, h)
        clipPath.addRoundRect(rectF, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        canvas.drawRect(0f, 0f, w, h, trackPaint)

        val totalBase = maxOf(required, earned + inProgress + sandboxAdded).coerceAtLeast(0.01)
        var cursorX = 0f

        if (earned > 0.01) {
            val segW = ((earned / totalBase) * w).toFloat()
            canvas.drawRect(cursorX, 0f, cursorX + segW, h, earnedPaint)
            cursorX += segW
        }
        if (inProgress > 0.01) {
            val segW = ((inProgress / totalBase) * w).toFloat()
            canvas.drawRect(cursorX, 0f, cursorX + segW, h, inProgPaint)
            cursorX += segW
        }
        if (sandboxAdded > 0.01) {
            val segW = ((sandboxAdded / totalBase) * w).toFloat()
            canvas.drawRect(cursorX, 0f, (cursorX + segW).coerceAtMost(w), h, sandboxPaint)
        }

        canvas.restoreToCount(saveCount)
    }
}
