package com.golfcam.app.data

import android.app.Activity
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode

class AndroidPairingCodeScanner(activity: Activity) {
    private val scanner = GmsBarcodeScanning.getClient(
        activity,
        GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .allowManualInput()
            .build()
    )

    fun scan(onSuccess: (String) -> Unit, onFailure: (String) -> Unit) {
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                barcode.rawValue?.let(onSuccess)
                    ?: onFailure("The scanned QR code did not contain pairing data.")
            }
            .addOnCanceledListener {
                onFailure("QR scanning was cancelled. You can try again.")
            }
            .addOnFailureListener {
                onFailure("Could not scan the GolfCam QR code. You can try again.")
            }
    }
}
