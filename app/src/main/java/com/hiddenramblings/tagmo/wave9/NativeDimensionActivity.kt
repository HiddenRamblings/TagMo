package com.hiddenramblings.tagmo.wave9

import android.app.PendingIntent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hiddenramblings.tagmo.R
import com.hiddenramblings.tagmo.parcelable
import com.hiddenramblings.tagmo.nfctech.NTAG215
import org.json.JSONArray
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Native implementation kept separate from the legacy LDTagEditor entry point. */
class NativeDimensionActivity : AppCompatActivity() {
    private enum class Mode { CHARACTER, VEHICLE }
    private enum class Operation { NONE, READ, WRITE }
    private data class Entry(val id: Int, val name: String)

    private lateinit var entries: List<Entry>
    private lateinit var typeGroup: RadioGroup
    private lateinit var picker: Spinner
    private lateinit var fullUpgrades: CheckBox
    private lateinit var status: TextView
    private lateinit var writeTagType: Spinner
    private var selectedMode = Mode.CHARACTER
    private var operation = Operation.NONE
    private var uid: String? = null
    private var selectedId = 1
    private var nfc: NfcAdapter? = null
    private var pendingIntent: PendingIntent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.native_dimension_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        entries = loadEntries()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        typeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(android.widget.RadioButton(context).apply { id = 1; text = getString(R.string.amiibo_character) })
            addView(android.widget.RadioButton(context).apply { id = 2; text = getString(R.string.native_dimension_vehicle_gadget) })
            check(1)
        }
        picker = Spinner(this)
        fullUpgrades = CheckBox(this).apply {
            text = getString(R.string.native_dimension_full_upgrades)
            visibility = android.view.View.GONE
        }
        writeTagType = Spinner(this).apply {
            adapter = ArrayAdapter.createFromResource(
                this@NativeDimensionActivity,
                R.array.native_dimension_tag_types,
                android.R.layout.simple_spinner_item
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        status = TextView(this).apply { text = getString(R.string.native_dimension_initial_prompt) }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val read = Button(this).apply { text = getString(R.string.native_dimension_read_button); setOnClickListener { begin(Operation.READ) } }
        val write = Button(this).apply { text = getString(R.string.write); setOnClickListener { begin(Operation.WRITE) } }
        actions.addView(read, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(write, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(typeGroup)
        root.addView(picker)
        root.addView(fullUpgrades)
        root.addView(writeTagType)
        root.addView(actions)
        root.addView(status)
        setContentView(root)
        typeGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedMode = if (checkedId == 1) Mode.CHARACTER else Mode.VEHICLE
            fullUpgrades.visibility = if (selectedMode == Mode.VEHICLE) android.view.View.VISIBLE else android.view.View.GONE
            updatePicker()
        }
        picker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                entriesForMode().getOrNull(position)?.let { selectedId = it.id }
            }
        }
        updatePicker()
        nfc = NfcAdapter.getDefaultAdapter(this)
        pendingIntent = PendingIntent.getActivity(this, 0, android.content.Intent(this, javaClass).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    }

    private fun entriesForMode() = entries.filter { (it.id < 1000) == (selectedMode == Mode.CHARACTER) }
    private fun updatePicker() {
        val values = entriesForMode()
        picker.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            values.map { getString(R.string.native_dimension_picker_item, it.name, it.id) }
        )
        values.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }?.let(picker::setSelection)
        if (values.isNotEmpty() && values.none { it.id == selectedId }) selectedId = values.first().id
    }
    private fun loadEntries(): List<Entry> {
        val result = ArrayList<Entry>()
        listOf("dimension/characters.json", "dimension/tokens.json").forEach { path ->
            val json = JSONArray(assets.open(path).bufferedReader().use { it.readText() })
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                result += Entry(item.getInt("id"), item.getString("name"))
            }
        }
        return result
    }
    private fun begin(next: Operation) {
        operation = next
        status.setText(R.string.topCenterTextMessage)
    }
    override fun onResume() {
        super.onResume()
        pendingIntent?.let { nfc?.enableForegroundDispatch(this, it, null, arrayOf(arrayOf(android.nfc.tech.NfcA::class.java.name))) }
    }
    override fun onPause() {
        nfc?.disableForegroundDispatch(this)
        super.onPause()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (operation == Operation.NONE) return
        val tag = intent.parcelable<Tag>(NfcAdapter.EXTRA_TAG) ?: return
        try {
            val mifare = NTAG215[tag] ?: throw IOException(getString(R.string.native_dimension_unsupported_tag))
            mifare.use {
                if (operation == Operation.READ) readToken(it, tag) else writeToken(it, tag)
            }
        } catch (error: Exception) {
            status.text = error.message ?: getString(R.string.native_dimension_tag_access_error)
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
        } finally {
            operation = Operation.NONE
        }
    }
    private fun readToken(tagDevice: NTAG215, tag: Tag) {
        val data = tagDevice.readPages(0x23)?.copyOf(16)
            ?: throw IOException(getString(R.string.native_dimension_read_error))
        val id = if (ByteBuffer.wrap(data, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int == 0) {
            CharacterCipher.decrypt(tag.id.toHexUid(), data.copyOfRange(4, 12))
        } else ByteBuffer.wrap(data, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val character = ByteBuffer.wrap(data, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int == 0
        selectedMode = if (character) Mode.CHARACTER else Mode.VEHICLE
        typeGroup.check(if (character) 1 else 2)
        selectedId = id
        updatePicker()
        fullUpgrades.isChecked = false
        val tagUid = tag.id.toHexUid()
        uid = tagUid
        val tokenName = entries.find { it.id == id }?.name
            ?: "${getString(R.string.unknown)} ($id)"
        status.text = getString(R.string.native_dimension_read_status, tokenName, getString(R.string.uid), tagUid)
    }
    private fun writeToken(tagDevice: NTAG215, tag: Tag) {
        val tagUid = tag.id.toHexUid()
        val tokenId = selectedId
        if (selectedMode == Mode.CHARACTER) {
            val encrypted = CharacterCipher.encrypt(tagUid, tokenId)
            tagDevice.writePage(0x24, encrypted.copyOfRange(0, 4))
            tagDevice.writePage(0x25, encrypted.copyOfRange(4, 8))
            tagDevice.writePage(0x26, ByteArray(4))
        } else {
            if (fullUpgrades.isChecked) {
                val upgradeBytes = VehicleUpgradeEncoder.maxUpgrades(this, tokenId)
                tagDevice.writePage(0x23, upgradeBytes.copyOfRange(0, 4))
                tagDevice.writePage(0x25, upgradeBytes.copyOfRange(4, 8))
            }
            val idBytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(tokenId).array()
            tagDevice.writePage(0x24, idBytes)
            tagDevice.writePage(0x26, byteArrayOf(0, 1, 0, 0))
        }
        val pwdPage = when (writeTagType.selectedItemPosition) { 1 -> 0x85; 2 -> 0xE5; else -> 0x2B }
        tagDevice.writePage(pwdPage, CharacterCipher.password(tagUid))
        uid = tagUid
        val tokenName = entries.find { it.id == tokenId }?.name
            ?: "${getString(R.string.unknown)} ($tokenId)"
        status.text = getString(R.string.native_dimension_write_status, tokenName, getString(R.string.uid), tagUid)
    }
    private fun ByteArray.toHexUid() = joinToString("") { "%02X".format(it.toInt() and 255) }
    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}

private object CharacterCipher {
    private const val DELTA = 0x9E3779B9.toInt()
    private fun u32(v: Long) = v and 0xffffffffL
    private fun rotateRight(v: Long, n: Int): Long {
        val shift = n and 31
        val right = v ushr shift
        val left = v shl ((32 - shift) and 31)
        return u32(right or left)
    }
    private fun scramble(uid: ByteArray, count: Int): Long {
        val base = byteArrayOf(-1,-1,-1,-1,-1,-1,-1,0xb7.toByte(),0xd5.toByte(),0xd7.toByte(),0xe6.toByte(),0xe7.toByte(),0xba.toByte(),0x3c,0xa8.toByte(),0xd8.toByte(),0x75,0x47,0x68,0xcf.toByte(),0x23,0xe9.toByte(),0xfe.toByte(),0xaa.toByte())
        uid.copyInto(base, 0, 0, minOf(uid.size, 9)); base[count * 4 - 1] = 0xaa.toByte()
        var v = 0L
        repeat(count) { i -> val b = ByteBuffer.wrap(base, i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            v = u32(b + rotateRight(v, 25) + rotateRight(v, 10) - v) }
        return v
    }
    private fun key(uid: String): LongArray { val bytes = uid.chunked(2).map { it.toInt(16).toByte() }.toByteArray(); return intArrayOf(3,4,5,6).map { scramble(bytes,it) }.toLongArray() }
    fun encrypt(uid: String, id: Int): ByteArray {
        val k = key(uid); var v0 = id.toLong() and 0xffffffffL; var v1 = v0; var sum = 0L
        repeat(32) { sum = u32(sum + (DELTA.toLong() and 0xffffffffL)); v0 = u32(v0 + ((((v1 shl 4) + k[0]) xor (v1 + sum) xor ((v1 ushr 5) + k[1])) and 0xffffffffL)); v1 = u32(v1 + ((((v0 shl 4) + k[2]) xor (v0 + sum) xor ((v0 ushr 5) + k[3])) and 0xffffffffL)) }
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(v0.toInt()).putInt(v1.toInt()).array()
    }
    fun decrypt(uid: String, encrypted: ByteArray): Int {
        val k = key(uid); val b = ByteBuffer.wrap(encrypted).order(ByteOrder.LITTLE_ENDIAN); var v0=b.int.toLong() and 0xffffffffL; var v1=b.int.toLong() and 0xffffffffL; var sum=0xC6EF3720L
        repeat(32) { v1=u32(v1-((((v0 shl 4)+k[2]) xor (v0+sum) xor ((v0 ushr 5)+k[3])) and 0xffffffffL)); v0=u32(v0-((((v1 shl 4)+k[0]) xor (v1+sum) xor ((v1 ushr 5)+k[1])) and 0xffffffffL)); sum=u32(sum-(DELTA.toLong() and 0xffffffffL)) }
        return v0.toInt()
    }
    fun password(uid: String): ByteArray {
        val base = "UUUUUUU(c) Copyright LEGO 2014AA".toByteArray(Charsets.US_ASCII)
        val bytes = uid.chunked(2).map { it.toInt(16).toByte() }.toByteArray(); bytes.copyInto(base); base[30]=0xaa.toByte();base[31]=0xaa.toByte()
        var v=0L; repeat(8) { i -> val b=ByteBuffer.wrap(base,i*4,4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL;v=u32(b+rotateRight(v,25)+rotateRight(v,10)-v) }
        val raw=ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()
        return raw.reversedArray()
    }
}

/** Port of LDTagEditor's mixed-radix vehicle upgrade encoder. */
private object VehicleUpgradeEncoder {
    private val countBySymbol = mapOf("h" to 5, "b" to 2, "t" to 2, "c" to 9, "s" to 4)

    fun maxUpgrades(activity: AppCompatActivity, id: Int): ByteArray {
        val vehicleData = JSONArray(activity.assets.open("dimension/vehicles.json").bufferedReader().use { it.readText() })
        val vehicle = (0 until vehicleData.length()).asSequence()
            .map { vehicleData.getJSONObject(it) }
            .firstOrNull { it.getString("ID").toInt() == id }
            ?: throw IOException(activity.getString(R.string.native_dimension_upgrade_data_unavailable))
        val mapNumber = vehicle.getString("Map").toInt()
        val matrix = JSONArray(activity.assets.open("dimension/upgrade-map.json").bufferedReader().use { it.readText() })
        val upgradeSymbols = (0 until matrix.length()).map { matrix.getJSONArray(it).getString(mapNumber - 1) }.drop(45).take(25)
        if (upgradeSymbols.size != 25) {
            throw IOException(activity.getString(R.string.native_dimension_upgrade_data_incomplete))
        }

        val radices = upgradeSymbols.map { symbol ->
            if (symbol.firstOrNull() in listOf('x', 'y', 'z')) symbol.drop(1).toIntOrNull() ?: 0
            else countBySymbol[symbol.take(1)] ?: 0
        }
        val reversedRadices = radices.reversed()
        val reversedWeights = ArrayList<BigInteger>(25)
        reversedRadices.forEachIndexed { index, radix ->
            val weight = if (index == 0) BigInteger.ONE else
                reversedWeights[index - 1].multiply(BigInteger.valueOf(reversedRadices[index - 1].toLong() + 1L))
            reversedWeights += weight
        }
        val weights = reversedWeights.reversed()
        var value = BigInteger.ZERO
        upgradeSymbols.forEachIndexed { index, symbol ->
            val maximum = if (symbol.firstOrNull() in listOf('x', 'y', 'z')) symbol.drop(1).toIntOrNull() ?: 0 else 1
            value = value.add(weights[index].multiply(BigInteger.valueOf(maximum.toLong())))
        }
        val raw = value.toByteArray().takeLast(8).toByteArray()
        val padded = ByteArray(8)
        raw.copyInto(padded, 8 - raw.size)
        return padded
    }
}
