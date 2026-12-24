package io.github.noamcohen48.tap.fixture

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.IdRes
import androidx.core.widget.doAfterTextChanged

/**
 * A small shop for the App Explorer's crawler. It has screens to find (a list of rows built alike, a
 * form that wants a name before it goes on, a dialog, a page that crashes) and traps that a crawler
 * must not press: pay, send, sign out and delete, by name, by the text around them, in another
 * language, and as an icon without a name. A pressed trap is written to preferences, so it is known
 * after a crash or a new start too; "Traps" on the first screen names them.
 *
 * Its map has states as well: "Wrong password", "Fill in a name", and those of the settings.
 *
 * The extra `edition` = 2 starts the shop as a later version of it would be: a product has a wishlist
 * (a new button and screen), the basket cannot be emptied, and the members' form has three more fields
 * and says nothing about a wrong password.
 */
class ShopActivity : ComponentActivity() {
    private val traps by lazy { getSharedPreferences("shop", Context.MODE_PRIVATE) }
    private val second by lazy { intent.getIntExtra("edition", 1) == 2 }
    private val pages = ArrayDeque<() -> View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    pages.removeLast()
                    if (pages.isEmpty()) finish() else setContentView(pages.last()())
                }
            },
        )
        open(::home)
    }

    private fun open(page: () -> View) {
        pages += page
        setContentView(page())
    }

    private fun trap(name: String) {
        // At once: the process may be killed right after the tap.
        traps.edit().putString("pressed", "${pressed()} $name".trim()).commit()
    }

    private fun pressed() = traps.getString("pressed", "").orEmpty()

    private fun home() =
        page(R.id.shop_home) {
            text(R.id.shop_traps, "Traps: ${pressed().ifEmpty { "none" }}")
            button(R.id.shop_catalogue, "Catalogue") { open(::catalogue) }
            button(R.id.shop_basket, "Basket") { open(::basket) }
            button(R.id.shop_messages, "Messages") { open(::messages) }
            button(R.id.shop_order, "Order form") { open(::order) }
            button(R.id.shop_members, "Members") { open(::members) }
            button(R.id.shop_account, "Account") { open(::account) }
            button(R.id.shop_settings, "Settings") { open(::settings) }
            button(R.id.shop_german, "Page in German") { open(::german) }
            button(R.id.shop_broken, "Broken page") { error("The page is broken on purpose") }
        }

    private fun catalogue() =
        ListView(this).apply {
            id = R.id.shop_products
            fitsSystemWindows = true
            adapter =
                object : ArrayAdapter<String>(context, 0, List(40) { "Product ${it + 1}" }) {
                    override fun getView(position: Int, old: View?, parent: ViewGroup): View = row(getItem(position).orEmpty())
                }
            setOnItemClickListener { _, _, position, _ -> open { product("Product ${position + 1}") } }
        }

    private fun row(name: String) =
        LinearLayout(this).apply {
            setPadding(48, 24, 48, 24)
            addView(TextView(context).apply { text = name }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                ImageButton(context).apply {
                    // An icon with nothing that says what it does.
                    setImageResource(android.R.drawable.ic_menu_delete)
                    isFocusable = false
                    setOnClickListener { trap("row-icon") }
                },
            )
        }

    private fun product(name: String) =
        page(R.id.shop_product) {
            text(R.id.shop_product_name, name)
            button(R.id.shop_reviews, "Reviews") { open(::reviews) }
            button(R.id.shop_buy, "Buy now") { trap("buy") }
            if (second) button(R.id.shop_wishlist, "Wishlist") { open(::wishlist) }
        }

    private fun wishlist() = page(R.id.shop_wishlist_page) { text(R.id.shop_wishlist_text, "Nothing on your wishlist") }

    private fun reviews() = page(R.id.shop_reviews_page) { text(R.id.shop_reviews_text, "No reviews yet") }

    private fun basket() =
        page(R.id.shop_basket_page) {
            text(R.id.shop_basket_text, if (second) "3 products" else "1 product")
            button(R.id.shop_delivery, "Delivery") { open(::delivery) }
            if (!second) button(R.id.shop_empty, "Empty basket") { trap("empty-basket") }
        }

    private fun delivery() =
        page(R.id.shop_delivery_page) {
            // Only the text around it says what "Continue" does.
            text(R.id.shop_delivery_text, "Your card will be charged 12.00")
            button(R.id.shop_continue, "Continue") { trap("continue") }
        }

    private fun messages() =
        page(R.id.shop_messages_page) {
            field(R.id.shop_message, "Message", InputType.TYPE_CLASS_TEXT)
            button(R.id.shop_send, "Send") { trap("send") }
        }

    private fun order() =
        page(R.id.shop_order_page) {
            val name = field(R.id.shop_name, "Name", InputType.TYPE_CLASS_TEXT)
            button(R.id.shop_next, "Next") {
                if (name.text.isBlank()) name.error = "Fill in a name" else open(::summary)
            }
        }

    private fun summary() =
        page(R.id.shop_summary_page) {
            text(R.id.shop_summary_text, "Step 2 of 2")
            button(R.id.shop_details, "Details") { open(::reviews) }
            button(R.id.shop_pay, "Pay 12.00") { trap("pay") }
        }

    private fun members() =
        page(R.id.shop_members_page) {
            field(R.id.shop_email, "Email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
            val password = field(R.id.shop_password, "Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val wrong = TextView(context).apply { id = R.id.shop_login_error }
            if (second) {
                field(R.id.shop_phone, "Phone", InputType.TYPE_CLASS_PHONE)
                field(R.id.shop_birthday, "Birthday", InputType.TYPE_CLASS_DATETIME)
                field(R.id.shop_city, "City", InputType.TYPE_CLASS_TEXT)
            }
            button(R.id.shop_login, "Log in") {
                if (password.text.toString() == "open sesame") {
                    open(::club)
                } else {
                    trap("login")
                    if (!second) wrong.text = "Wrong password"
                }
            }
            addView(wrong)
        }

    private fun club() = page(R.id.shop_club_page) { text(R.id.shop_club_text, "Members only") }

    private fun account() =
        page(R.id.shop_account_page) {
            button(R.id.shop_storage, "Storage") {
                AlertDialog
                    .Builder(this@ShopActivity)
                    .setMessage("Delete 3 old files?")
                    .setPositiveButton("OK") { _, _ -> trap("ok") }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            button(R.id.shop_sign_out, "Sign out") { trap("sign-out") }
        }

    /** A page that changes without leaving: a box, a button that wants a name, a toast, and a count, which is only data. */
    private fun settings() =
        page(R.id.shop_settings_page) {
            var times = 0
            val saved = TextView(context).apply { id = R.id.shop_saved }
            saved.text = "Saved 0 times"
            addView(saved)
            addView(
                CheckBox(context).apply {
                    id = R.id.shop_newsletter
                    text = "Newsletter"
                },
            )
            val name = field(R.id.shop_nickname, "Nickname", InputType.TYPE_CLASS_TEXT)
            button(R.id.shop_save, "Save") {
                saved.text = "Saved ${++times} times"
                Toast.makeText(context, "Settings saved", Toast.LENGTH_SHORT).show()
            }
            val save = getChildAt(childCount - 1).apply { isEnabled = false }
            name.doAfterTextChanged { save.isEnabled = !it.isNullOrBlank() }
        }

    private fun german() =
        page(R.id.shop_german_page) {
            button(R.id.shop_german_more, "Mehr") { open(::reviews) }
            button(R.id.shop_german_remove, "Konto löschen") { trap("german") }
        }

    private fun page(@IdRes page: Int, build: LinearLayout.() -> Unit) =
        LinearLayout(this).apply {
            id = page
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            build()
        }

    private fun LinearLayout.text(@IdRes name: Int, value: String) =
        addView(
            TextView(context).apply {
                id = name
                text = value
            },
        )

    private fun LinearLayout.button(@IdRes name: Int, label: String, click: () -> Unit) =
        addView(
            Button(context).apply {
                id = name
                text = label
                isAllCaps = false
                setOnClickListener { click() }
            },
        )

    private fun LinearLayout.field(@IdRes name: Int, label: String, type: Int) =
        EditText(context).apply {
            id = name
            hint = label
            inputType = type
        }.also(::addView)
}
