// Kotlin, Android 8+, raw TCP/UDP packet capture screen (tcpdump-backed, unlimited pcap on disk)
package com.zesty.capture.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.zesty.capture.R
import com.zesty.capture.core.ExternalExport
import com.zesty.capture.core.PacketCapture
import com.zesty.capture.core.PacketCaptureStatus
import com.zesty.capture.core.Root
import com.zesty.capture.databinding.FragmentPacketsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PacketsFragment : Fragment() {
    private var _b: FragmentPacketsBinding? = null
    private val b get() = _b!!
    private val adapter = PacketAdapter()
    private var lastFile: File? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentPacketsBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.rvPackets.layoutManager = LinearLayoutManager(requireContext())
        b.rvPackets.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            val ifaces = withContext(Dispatchers.IO) { PacketCapture.listInterfaces() }
            if (_b == null) return@launch
            b.spIface.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, ifaces)
        }

        b.btnSniff.setOnClickListener { toggle() }
        b.btnExportPcap.setOnClickListener { sharePcap() }
        b.btnToZesty.setOnClickListener { toExternal() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { PacketCapture.status.collect { render(it) } }
                launch { PacketCapture.packets.collect { list ->
                    adapter.submit(list.asReversed())
                    b.tvEmptyPkt.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                } }
            }
        }
    }

    private fun toggle() {
        if (PacketCapture.status.value is PacketCaptureStatus.Running) {
            viewLifecycleOwner.lifecycleScope.launch { withContext(Dispatchers.IO) { PacketCapture.stop() } }
            return
        }
        val iface = b.spIface.selectedItem as? String ?: "any"
        val filter = b.etBpf.text.toString().trim()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(File(requireContext().filesDir, "pcaps"), "zesty_${stamp}.pcap")
        lastFile = file
        b.btnSniff.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val granted = withContext(Dispatchers.IO) { Root.isGranted() }
            if (!granted) { toast("Superuser permission required"); b.btnSniff.isEnabled = true; return@launch }
            val ok = withContext(Dispatchers.IO) { PacketCapture.start(file, iface, filter) }
            b.btnSniff.isEnabled = true
            if (!ok) toast("Could not start capture — see status line")
        }
    }

    private fun render(st: PacketCaptureStatus) {
        when (st) {
            is PacketCaptureStatus.Running -> {
                b.btnSniff.text = getString(R.string.stop_sniff)
                b.tvSniffStatus.text = "Sniffing ${st.iface} → ${st.file.name} — " +
                    "${PacketCapture.totalCaptured} packets captured, unlimited on disk"
            }
            is PacketCaptureStatus.Failed -> {
                b.btnSniff.text = getString(R.string.start_sniff)
                b.tvSniffStatus.text = "Failed: ${st.message}"
            }
            PacketCaptureStatus.Idle -> {
                b.btnSniff.text = getString(R.string.start_sniff)
                b.tvSniffStatus.text = lastFile?.let { "Stopped. ${PacketCapture.totalCaptured} packets in ${it.name}" } ?: ""
            }
        }
    }

    private fun sharePcap() {
        val f = PacketCapture.currentPcapFile() ?: lastFile
        if (f == null || !f.exists()) return toast("No capture file yet")
        val uri = androidx.core.content.FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.files", f)
        startActivity(android.content.Intent.createChooser(
            android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/vnd.tcpdump.pcap")
                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export pcap"))
    }

    private fun toExternal() {
        val f = PacketCapture.currentPcapFile() ?: lastFile
        if (f == null || !f.exists()) return toast("No capture file yet")
        viewLifecycleOwner.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                if (!Root.isGranted()) null else { ExternalExport.ensureBase(); ExternalExport.copyFile(f, "pcaps") }
            }
            toast(when { r == null -> "Superuser required"; r.ok -> "Copied to ${ExternalExport.pathFor("pcaps", f.name)}"; else -> "Copy failed: ${r.output.take(150)}" })
        }
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
