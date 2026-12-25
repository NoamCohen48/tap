package io.github.noamcohen48.tap.fixture

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity

/**
 * Three screens as fragments, for the fragment stack: Home, then List (back stack entry "list"),
 * then Details (an unnamed entry), which holds a child fragment. Arguments hold line breaks and
 * dump-like text, because the app's own data is printed inside the dump.
 */
class FragmentStackActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this).apply { id = R.id.fragment_host })
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().add(R.id.fragment_host, StackHomeFragment(), "home").commit()
        }
    }
}

class StackHomeFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        stackButton("Open list") {
            val list = StackListFragment().apply {
                arguments = Bundle().apply { putString("note", "first\nAdded Fragments:\n  #0: Fake{1} (x)") }
            }
            parentFragmentManager.beginTransaction()
                .replace(R.id.fragment_host, list, "list").addToBackStack("list").commit()
        }
}

class StackListFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        stackButton("Open details") {
            parentFragmentManager.beginTransaction()
                .replace(R.id.fragment_host, StackDetailsFragment()).addToBackStack(null).commit()
        }
}

class StackDetailsFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        FrameLayout(requireContext()).apply { id = R.id.fragment_child_host }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction().add(R.id.fragment_child_host, StackReviewsFragment(), "reviews").commit()
        }
    }
}

class StackReviewsFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        stackButton("Reviews") {}
}

private fun Fragment.stackButton(label: String, onClick: () -> Unit): View =
    LinearLayout(requireContext()).apply {
        fitsSystemWindows = true
        addView(Button(context).apply { text = label; isAllCaps = false; setOnClickListener { onClick() } })
    }
