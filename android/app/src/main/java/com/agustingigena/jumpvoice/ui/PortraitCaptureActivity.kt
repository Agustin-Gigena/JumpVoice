package com.agustingigena.jumpvoice.ui

import com.journeyapps.barcodescanner.CaptureActivity

/**
 * ZXing's default CaptureActivity is declared as sensorLandscape in its manifest.
 * Declaring this subclass as portrait keeps the QR scanner upright on phones.
 */
class PortraitCaptureActivity : CaptureActivity()
