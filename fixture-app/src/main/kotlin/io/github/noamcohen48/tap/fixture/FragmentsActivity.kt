package io.github.noamcohen48.tap.fixture

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2

/**
 * One activity that is always there (its status line and bottom bar) and pages that change inside
 * it, for `reachable`: which page is on top? "Home" has a title and a button at the top of the
 * page. "Details", an opaque page whose title is at the bottom, opens over Home's spot with
 * `replace()`, with `add()` (Home stays underneath and touches on Details' empty area fall through
 * to it) or with `add()` and a clickable root (they do not). "Pager" replaces Home with a
 * `ViewPager2` that keeps its neighbour page loaded. The status line counts Home's clicks and
 * lists the loaded pager pages.
 */
class FragmentsActivity : FragmentActivity() {
    private var home = 0
    private val loaded = sortedSetOf<Int>()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { id = R.id.fragments_status }
        update()
        val bar =
            LinearLayout(this).apply {
                id = R.id.fragments_bar
                addView(opener(R.id.open_replace, "Replace") { open(DetailsFragment(), replace = true) })
                addView(opener(R.id.open_add, "Add") { open(DetailsFragment(), replace = false) })
                addView(opener(R.id.open_add_clickable, "Add solid") { open(DetailsFragment.clickable(), replace = false) })
                addView(opener(R.id.open_pager, "Pager") { open(PagerFragment(), replace = true) })
            }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(status)
                addView(
                    FrameLayout(context).apply { id = R.id.fragments_page },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
                )
                addView(bar)
            },
        )
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().add(R.id.fragments_page, HomeFragment()).commit()
        }
    }

    private fun opener(
        id: Int,
        label: String,
        onClick: () -> Unit,
    ) = Button(this).apply {
        this.id = id
        text = label
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun open(
        page: Fragment,
        replace: Boolean,
    ) {
        supportFragmentManager
            .beginTransaction()
            .apply { if (replace) replace(R.id.fragments_page, page) else add(R.id.fragments_page, page) }
            .addToBackStack(null)
            .commit()
    }

    fun homeClicked() {
        home++
        update()
    }

    fun pageLoaded(number: Int) {
        loaded += number
        update()
    }

    private fun update() {
        status.text = "Fragments: home=$home loaded=${loaded.joinToString(",")}"
    }
}

class HomeFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(title(R.id.home_title, "Home"))
            addView(
                Button(context).apply {
                    id = R.id.home_button
                    text = "Home button"
                    isAllCaps = false
                    setOnClickListener { (requireActivity() as FragmentsActivity).homeClicked() }
                },
            )
        }
}

class DetailsFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        FrameLayout(requireContext()).apply {
            setBackgroundColor(Color.rgb(220, 235, 255))
            isClickable = arguments?.getBoolean(CLICKABLE) == true
            addView(
                title(R.id.details_title, "Details"),
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
        }

    companion object {
        private const val CLICKABLE = "clickable"

        fun clickable() = DetailsFragment().apply { arguments = Bundle().apply { putBoolean(CLICKABLE, true) } }
    }
}

class PagerFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        ViewPager2(requireContext()).apply {
            id = R.id.pager
            offscreenPageLimit = 1
            adapter =
                object : FragmentStateAdapter(this@PagerFragment) {
                    override fun getItemCount() = 2

                    override fun createFragment(position: Int) =
                        PageFragment().apply { arguments = Bundle().apply { putInt(PageFragment.NUMBER, position + 1) } }
                }
        }
}

class PageFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val number = requireArguments().getInt(NUMBER)
        (requireActivity() as FragmentsActivity).pageLoaded(number)
        return FrameLayout(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addView(title(R.id.pager_title, "Page $number"))
        }
    }

    companion object {
        const val NUMBER = "number"
    }
}

/** A page's identifier as apps have it: a plain label that takes no touches. */
private fun Fragment.title(
    id: Int,
    label: String,
) = TextView(requireContext()).apply {
    this.id = id
    text = label
    textSize = 24f
    setPadding(32, 32, 32, 32)
}
