package com.mobincube.pronosticos_parley_copy.sc_55UCEB;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdOptions;
import com.google.android.gms.ads.nativead.NativeAdView;

import com.mobincube.pronosticos_parley_copy.sc_55UCEB.eeprom.EepromProtocol;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.eeprom.I2cProtocol;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.eeprom.SpiProtocol;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.exception.HexParseException;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.file.FileManager;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.file.IntelHexFormat;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.AboutActivity;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.FirmwareActivity;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.HexViewerHelper;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.LogHelper;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.PrivacyPolicyActivity;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.usb.ProtocolState;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.usb.UsbSerialListener;
import com.mobincube.pronosticos_parley_copy.sc_55UCEB.usb.UsbSerialManager;
import com.hoho.android.usbserial.driver.UsbSerialPort;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements UsbSerialListener {

    private static final String TAG = "MainActivity";

    private UsbSerialManager serialManager;

    private Button btnConnect, btnDisconnect, btnRead, btnWrite, btnErase,
                   btnVerify, btnSave, btnClearLog, btnScan, btnFullDump;
    private Spinner  spinnerProtocol, spinnerModel;
    private TextView tvStatusLabel,   tvInstructions;
    private View     statusDot,        layoutStatus;

    // ── Google AdMob ────────────────────────────────────────────────────────
    private FrameLayout  bannerContainer;
    private AdView       adViewBanner;
    private boolean      bannerLoaded = false;
    private View         nativeAdCard;
    private NativeAdView nativeAdView;
    private NativeAd     currentNativeAd;

    // Interstitial "TerminacionProceso": se precarga al iniciar una operación
    // larga y se muestra al terminar, con cooldown para no saturar al usuario.
    private InterstitialAd currentInterstitialAd;
    private long           interstitialLoadedAt = 0;
    private long           lastInterstitialShownAt = 0;
    private boolean        interstitialLoading = false;

    private static final String INTERSTITIAL_AD_UNIT_ID =
            "ca-app-pub-5141499161332805/4416540427";
    private static final long INTERSTITIAL_TTL_MS = 60 * 60 * 1000L;
    private static final long INTERSTITIAL_COOLDOWN_MS = 3 * 60 * 1000L;

    // ── Estado de la máquina ────────────────────────────────────────────────
    private volatile ProtocolState state = ProtocolState.IDLE;

    // ── Caché del protocolo activo ──────────────────────────────────────────
    private volatile EepromProtocol cachedProtocol;
    private volatile int            cachedModelIndex;
    private volatile int            cachedPageSize;

    // ── Full Dump SPI ───────────────────────────────────────────────────────
    private volatile boolean pendingFullDump = false;

    // ── Scan combinado I2C+SPI ──────────────────────────────────────────────
    private byte[] scanI2cAddresses;   // Resultado del I2C scan (dirs 7-bit)
    private byte[] scanJedecId;        // Resultado JEDEC 3 bytes (o null)

    // ── Helpers de UI ───────────────────────────────────────────────────────
    private LogHelper       logHelper;
    private HexViewerHelper hexHelper;

    // ── Gestión de Energía (WakeLock) ─────────────────────────────────────────
    private android.os.PowerManager.WakeLock wakeLock;

    private synchronized void acquireWakeLock() {
        if (wakeLock == null) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ComunicadorOTG:OperationWakeLock");
            }
        }
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire();
        }
    }

    private synchronized void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {}
        }
    }

    // ── Buffers y contadores ────────────────────────────────────────────────
    private byte[]                writeDataBuffer;
    private byte[]                eepromBuffer;
    private volatile int          currentAddress = 0;
    private volatile int          totalSize      = 0;
    private volatile int          chunkBytesReceived = 0; // FIX: contador persistente por chunk
    private ByteArrayOutputStream readStream;

    private static final int MAX_WRITE_CHUNK = 64;
    private static final int READ_CHUNK      = 64;

    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable timeoutRunnable;

    private final I2cProtocol i2cProtocol = new I2cProtocol();
    private final SpiProtocol spiProtocol = new SpiProtocol();

    private androidx.activity.result.ActivityResultLauncher<Intent> filePickerLauncher;

    // =========================================================================
    // LIFECYCLE
    // =========================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Pantalla completa inmersiva, igual que PIC k150 / Flash SPI Tool / EEPROM Flasher.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(
                    androidx.core.content.ContextCompat.getColor(this, R.color.bg_header));
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        androidx.appcompat.widget.Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        View vistaPrincipal = findViewById(R.id.main);
        if (vistaPrincipal != null) {
            aplicarWindowInsets(vistaPrincipal);
        }
        ocultarBarrasSistema();

        filePickerLauncher = registerForActivityResult(
                new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Uri uri = result.getData().getData();
                        if (uri != null) prepareWriteData(uri);
                    }
                });

        initViews();
        setupSpinners();

        serialManager = new UsbSerialManager(this, this);
        updateUIState(false);

        btnConnect.setOnClickListener(v    -> connectSerial());
        btnDisconnect.setOnClickListener(v -> disconnectSerial());
        btnRead.setOnClickListener(v       -> startRead());
        btnWrite.setOnClickListener(v      -> startWrite());
        btnErase.setOnClickListener(v      -> startErase());
        btnVerify.setOnClickListener(v     -> startVerify());
        btnSave.setOnClickListener(v       -> saveBuffer());
        btnClearLog.setOnClickListener(v   -> clearLog());
        btnScan.setOnClickListener(v       -> startScan());
        btnFullDump.setOnClickListener(v   -> startFullDump());

        timeoutRunnable = () -> {
            if (state != ProtocolState.IDLE) {
                log("⚠ Timeout sin respuesta (estado: " + state + ").");
                if (state == ProtocolState.FULL_DUMPING)
                    log("  SPI: verifica que el modelo coincida con el chip real.");
                Toast.makeText(this, R.string.toast_timeout, Toast.LENGTH_SHORT).show();
                state = ProtocolState.IDLE;
                pendingFullDump = false;
                updateUIState(serialManager.isConnected());
                hexHelper.dismiss();
                releaseWakeLock();
            }
        };

        initAds();
    }

    // ── initViews ─────────────────────────────────────────────────────────
    private void initViews() {
        btnConnect    = findViewById(R.id.btnConnect);
        btnDisconnect = findViewById(R.id.btnDisconnect);
        btnRead       = findViewById(R.id.btnRead);
        btnWrite      = findViewById(R.id.btnWrite);
        btnErase      = findViewById(R.id.btnErase);
        btnVerify     = findViewById(R.id.btnVerify);
        btnSave       = findViewById(R.id.btnSave);
        btnClearLog   = findViewById(R.id.btnClearLog);
        btnScan       = findViewById(R.id.btnScan);
        btnFullDump   = findViewById(R.id.btnFullDump);
        spinnerProtocol = findViewById(R.id.spinnerProtocol);
        spinnerModel    = findViewById(R.id.spinnerModel);
        tvStatusLabel   = findViewById(R.id.tvStatusLabel);
        tvInstructions  = findViewById(R.id.tvInstructions);
        statusDot       = findViewById(R.id.statusDot);
        layoutStatus    = findViewById(R.id.layoutStatus);

        bannerContainer = findViewById(R.id.bannerContainer);
        nativeAdCard    = findViewById(R.id.nativeAdCard);
        nativeAdView    = findViewById(R.id.nativeAdView);

        TextView   tvLog   = findViewById(R.id.tvLog);
        ScrollView scroll  = findViewById(R.id.scrollLog);
        logHelper  = new LogHelper(this, tvLog, scroll);
        hexHelper  = new HexViewerHelper(this);
    }

    // ── Spinners ──────────────────────────────────────────────────────────
    private void setupSpinners() {
        ArrayAdapter<CharSequence> pa = ArrayAdapter.createFromResource(
                this, R.array.eeprom_protocols, android.R.layout.simple_spinner_item);
        pa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerProtocol.setAdapter(pa);

        spinnerProtocol.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                updateModelSpinner(pos);
                tvInstructions.setText(pos == 0 ? R.string.instructions_i2c : R.string.instructions_spi);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
    }

    private EepromProtocol getActiveProtocol() {
        return spinnerProtocol.getSelectedItemPosition() == 0 ? i2cProtocol : spiProtocol;
    }

    private void updateModelSpinner(int protocolIndex) {
        int res = (protocolIndex == 0) ? R.array.eeprom_i2c_sizes : R.array.eeprom_spi_sizes;
        ArrayAdapter<CharSequence> a = ArrayAdapter.createFromResource(
                this, res, android.R.layout.simple_spinner_item);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerModel.setAdapter(a);
    }

    private void cacheProtocol() {
        cachedProtocol   = getActiveProtocol();
        cachedModelIndex = spinnerModel.getSelectedItemPosition();
        cachedPageSize   = cachedProtocol.getPageSize(cachedModelIndex);
    }

    // =========================================================================
    // CONEXIÓN SERIAL
    // =========================================================================

    private void connectSerial() {
        serialManager.setSerialParameters(9600, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
        log("Conectando a 9600 baud...");
        serialManager.connect();
    }

    private void disconnectSerial() {
        log("Desconectando...");
        releaseWakeLock();
        serialManager.disconnect();
    }

    private void log(String msg) { if (logHelper != null) logHelper.log(msg); }

    // =========================================================================
    // LECTURA por chunks
    // =========================================================================

    private void startRead() {
        if (!serialManager.isConnected()) {
            Toast.makeText(this, R.string.toast_connect_first, Toast.LENGTH_SHORT).show();
            return;
        }
        acquireWakeLock();
        cacheProtocol();
        totalSize      = cachedProtocol.getTotalSize(cachedModelIndex);
        currentAddress = 0;
        readStream     = new ByteArrayOutputStream();
        state          = ProtocolState.READING;
        preloadInterstitialAd();

        log("Leyendo " + totalSize + " bytes [" + spinnerModel.getSelectedItem() + "]...");
        hexHelper.showPopup(getString(R.string.popup_reading), totalSize);
        updateUIState(true);
        requestNextReadChunk();
    }

    private void requestNextReadChunk() {
        if (state != ProtocolState.READING) return;
        if (currentAddress >= totalSize)    { finishRead(); return; }
        int len = Math.min(READ_CHUNK, totalSize - currentAddress);
        chunkBytesReceived = 0;  // FIX: reiniciar contador al inicio de cada chunk
        serialManager.sendData(
                cachedProtocol.buildReadCommand(currentAddress, len, cachedModelIndex));
        resetTimeout(10000);
    }

    private void finishRead() {
        mainHandler.post(() -> {
            state = ProtocolState.IDLE;
            cancelTimeout();
            releaseWakeLock();
            eepromBuffer = readStream.toByteArray();
            log("✓ Lectura completada: " + eepromBuffer.length + " bytes.");
            Toast.makeText(this, R.string.toast_read_complete, Toast.LENGTH_SHORT).show();
            updateUIState(true);
            hexHelper.renderFinal(eepromBuffer);
            hexHelper.updateProgress(eepromBuffer.length);
            maybeShowInterstitialOnProcessEnd();
        });
    }

    // =========================================================================
    // ESCRITURA por chunks
    // =========================================================================

    private void startWrite() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        filePickerLauncher.launch(i);
    }

    private void prepareWriteData(Uri uri) {
        try {
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[1024]; int n;
            while ((n = is.read(tmp, 0, tmp.length)) != -1) buf.write(tmp, 0, n);
            buf.flush(); is.close();
            byte[] raw = buf.toByteArray();

            cacheProtocol();
            int memSize = cachedProtocol.getTotalSize(cachedModelIndex);
            String fname = "Archivo";
            android.database.Cursor c =
                    getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx != -1) fname = c.getString(idx);
                c.close();
            }
            log("Archivo: " + fname + " (" + raw.length + " B)");

            if (fname.toLowerCase(java.util.Locale.ROOT).endsWith(".hex")
                    || (raw.length > 0 && raw[0] == ':')) {
                log("Intel Hex detectado, parseando...");
                try {
                    writeDataBuffer = IntelHexFormat.parseIntelHex(raw, memSize);
                    log("Hex → " + writeDataBuffer.length + " bytes.");
                } catch (HexParseException ex) {
                    log("Hex parse error: " + ex.getMessage() + " — usando binario.");
                    writeDataBuffer = raw;
                }
            } else {
                writeDataBuffer = raw;
            }

            if (writeDataBuffer.length > memSize) {
                log("Error: archivo (" + writeDataBuffer.length + " B) > memoria (" + memSize + " B).");
                Toast.makeText(this, R.string.toast_file_exceeds_capacity, Toast.LENGTH_LONG).show();
                return;
            }

            totalSize = writeDataBuffer.length;
            acquireWakeLock();
            state = ProtocolState.WRITING;
            currentAddress = 0;
            preloadInterstitialAd();
            log("Escribiendo " + totalSize + " bytes...");
            hexHelper.showPopup(getString(R.string.popup_writing), totalSize);
            updateUIState(true);
            sendNextWriteChunk();

        } catch (Exception e) {
            Log.e(TAG, "prepareWriteData", e);
            Toast.makeText(this, getString(R.string.toast_error_prefix) + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void sendNextWriteChunk() {
        if (state != ProtocolState.WRITING) return;
        if (currentAddress >= writeDataBuffer.length) { finishWrite(); return; }

        int toNext = cachedPageSize - (currentAddress % cachedPageSize);
        int limit  = Math.min(toNext, MAX_WRITE_CHUNK);
        int len    = Math.min(limit, writeDataBuffer.length - currentAddress);

        try {
            ByteArrayOutputStream cs = new ByteArrayOutputStream();
            cs.write(cachedProtocol.buildWriteCommandBase(currentAddress, len, cachedModelIndex));
            cs.write(writeDataBuffer, currentAddress, len);
            serialManager.sendData(cs.toByteArray());
            resetTimeout(10000);
        } catch (Exception e) { Log.e(TAG, "sendNextWriteChunk", e); }
    }

    private void finishWrite() {
        mainHandler.post(() -> {
            state = ProtocolState.IDLE;
            cancelTimeout();
            releaseWakeLock();
            log("✓ Escritura completada: " + writeDataBuffer.length + " bytes.");
            Toast.makeText(this, R.string.toast_write_complete, Toast.LENGTH_SHORT).show();
            updateUIState(true);
            hexHelper.updateProgress(writeDataBuffer.length);
            hexHelper.renderFinal(writeDataBuffer);
            maybeShowInterstitialOnProcessEnd();
        });
    }

    // =========================================================================
    // BORRADO
    // =========================================================================

    private void startErase() {
        if (!serialManager.isConnected()) return;
        acquireWakeLock();
        cacheProtocol();
        preloadInterstitialAd();
        byte[] cmd = cachedProtocol.buildEraseCommand(cachedModelIndex);

        if (cmd == null) {
            int sz = cachedProtocol.getTotalSize(cachedModelIndex);
            log("Borrando I2C (" + sz + " B con 0xFF)...");
            writeDataBuffer = new byte[sz];
            java.util.Arrays.fill(writeDataBuffer, (byte) 0xFF);
            totalSize = sz; state = ProtocolState.WRITING; currentAddress = 0;
            hexHelper.showPopup(getString(R.string.popup_erasing_i2c), sz);
            updateUIState(true);
            sendNextWriteChunk();
        } else {
            log("Chip Erase SPI (puede tardar varios minutos)...");
            state = ProtocolState.ERASING;
            serialManager.sendData(cmd);
            hexHelper.showPopup(getString(R.string.popup_erasing_spi), 1);
            updateUIState(true);
            resetTimeout(300000);
        }
    }

    private void finishErase() {
        mainHandler.post(() -> {
            state = ProtocolState.IDLE;
            cancelTimeout();
            releaseWakeLock();
            log("✓ Borrado completado.");
            Toast.makeText(this, R.string.toast_erase_complete, Toast.LENGTH_SHORT).show();
            updateUIState(serialManager.isConnected());
            hexHelper.dismiss();
            maybeShowInterstitialOnProcessEnd();
        });
    }

    // =========================================================================
    // VERIFICACIÓN (local)
    // =========================================================================

    private void startVerify() {
        if (eepromBuffer == null || writeDataBuffer == null) {
            Toast.makeText(this, R.string.toast_need_data_and_file, Toast.LENGTH_SHORT).show();
            return;
        }
        log("Verificando datos...");
        int size = Math.min(eepromBuffer.length, writeDataBuffer.length);
        int errors = 0;
        for (int i = 0; i < size; i++) {
            if (eepromBuffer[i] != writeDataBuffer[i]) {
                if (errors < 10) log(String.format("  Diff 0x%06X: leído=0x%02X esperado=0x%02X",
                        i, eepromBuffer[i] & 0xFF, writeDataBuffer[i] & 0xFF));
                errors++;
            }
        }
        if (errors == 0) {
            log("✓ VERIFICACIÓN OK: datos coinciden perfectamente.");
            Toast.makeText(this, R.string.toast_verify_success, Toast.LENGTH_SHORT).show();
        } else {
            log("✗ " + errors + " diferencias encontradas.");
            Toast.makeText(this, getString(R.string.toast_verify_differences, errors), Toast.LENGTH_LONG).show();
        }
    }

    // =========================================================================
    // SCAN / JEDEC ID
    // =========================================================================

    private void startScan() {
        if (!serialManager.isConnected()) return;
        acquireWakeLock();
        // Siempre escanear ambos buses: primero I2C, luego JEDEC SPI
        scanI2cAddresses = null;
        scanJedecId = null;
        state = ProtocolState.SCANNING_BOTH_I2C;
        readStream = new ByteArrayOutputStream();
        log("Escaneando bus I2C...");
        serialManager.sendData(new byte[]{0x49, 0x53});  // I2C Scan
        resetTimeout(12000);
        updateUIState(true);
    }

    // =========================================================================
    // FULL DUMP
    // =========================================================================

    private void startFullDump() {
        if (!serialManager.isConnected()) return;
        acquireWakeLock();
        cacheProtocol();
        preloadInterstitialAd();

        if (cachedProtocol instanceof I2cProtocol) {
            int sz = cachedProtocol.getTotalSize(cachedModelIndex);
            if (sz > 65535) sz = 65535;
            totalSize = sz;
            currentAddress = 0;
            readStream = new ByteArrayOutputStream();
            state = ProtocolState.READING;

            log("Volcado I2C (" + sz + " B en bloques de " + READ_CHUNK + " B)...");
            hexHelper.showPopup(getString(R.string.popup_dumping_i2c), sz);
            updateUIState(true);
            requestNextReadChunk();

        } else {
            pendingFullDump = true;
            state = ProtocolState.SCANNING_ID;
            readStream = new ByteArrayOutputStream();
            log("Detectando chip SPI via JEDEC antes del volcado...");
            serialManager.sendData(new byte[]{0x50, 0x4A});
            resetTimeout(3000);
            updateUIState(true);
        }
    }

    private void startFullDumpAfterJedec(byte mfr, byte memType, byte cap) {
        int capVal = cap & 0xFF;
        if (mfr == (byte) 0xFF || mfr == 0x00 || capVal < 0x10 || capVal > 0x1C) {
            log(String.format("✗ JEDEC inválido (%02X %02X %02X). Verifica CS/SCK/MOSI/MISO.",
                    mfr & 0xFF, memType & 0xFF, capVal));
            state = ProtocolState.IDLE;
            pendingFullDump = false;
            updateUIState(serialManager.isConnected());
            releaseWakeLock();
            return;
        }

        totalSize = 1 << capVal;
        int sizeKB = totalSize / 1024;
        log(String.format("Chip detectado: JEDEC %02X %02X %02X → %s KB",
                mfr & 0xFF, memType & 0xFF, capVal,
                sizeKB >= 1024 ? (sizeKB / 1024) + " MB (" + sizeKB + " KB)" : sizeKB + " KB"));

        state = ProtocolState.FULL_DUMPING;
        currentAddress = 0;
        readStream = new ByteArrayOutputStream();
        pendingFullDump = false;

        mainHandler.post(() -> {
            hexHelper.showPopup(getString(R.string.popup_dumping_spi, sizeKB), totalSize);
            serialManager.sendData(new byte[]{0x50, 0x46});
            resetTimeout(20000);
        });
    }

    // =========================================================================
    // GUARDAR
    // =========================================================================

    private void clearLog() {
        if (logHelper != null) { logHelper.clear(); log("Log limpiado."); }
    }

    private void saveBuffer() {
        if (eepromBuffer == null || eepromBuffer.length == 0) {
            Toast.makeText(this, R.string.toast_no_data_to_save, Toast.LENGTH_SHORT).show();
            return;
        }
        // Copiar referencia para el hilo background
        final byte[] dataCopy = eepromBuffer;
        log("Exportando " + dataCopy.length + " bytes (.bin + .hex)...");
        Toast.makeText(this, R.string.toast_exporting, Toast.LENGTH_SHORT).show();

        bgExecutor.execute(() -> {
            try {
                File dir = FileManager.saveMemoryDump(dataCopy);
                mainHandler.post(() -> {
                    log("✓ Guardado en " + dir.getAbsolutePath());
                    Toast.makeText(this, R.string.toast_saved_to_downloads, Toast.LENGTH_LONG).show();
                });
            } catch (IllegalArgumentException e) {
                mainHandler.post(() ->
                        Toast.makeText(this, R.string.toast_no_data_to_save, Toast.LENGTH_SHORT).show());
            } catch (java.io.IOException e) {
                final String msg = e.getMessage();
                mainHandler.post(() -> log("Error I/O guardando: " + msg));
            }
        });
    }

    // =========================================================================
    // TIMEOUT
    // =========================================================================

    private void resetTimeout(long ms) {
        mainHandler.removeCallbacks(timeoutRunnable);
        mainHandler.postDelayed(timeoutRunnable, ms);
    }

    private void cancelTimeout() { mainHandler.removeCallbacks(timeoutRunnable); }

    // =========================================================================
    // UI STATE
    // =========================================================================

    private void updateUIState(final boolean connected) {
        runOnUiThread(() -> {
            btnConnect.setEnabled(!connected);
            btnDisconnect.setEnabled(connected);
            boolean busy = state != ProtocolState.IDLE;
            btnRead.setEnabled(connected && !busy);
            btnWrite.setEnabled(connected && !busy);
            btnErase.setEnabled(connected && !busy);
            btnScan.setEnabled(connected && !busy);
            btnFullDump.setEnabled(connected && !busy);
            btnVerify.setEnabled(!busy && eepromBuffer != null && writeDataBuffer != null);
            btnSave.setEnabled(!busy && eepromBuffer != null);
            spinnerProtocol.setEnabled(!busy);
            spinnerModel.setEnabled(!busy);

            if (connected) {
                if (statusDot != null) statusDot.setBackgroundColor(
                        androidx.core.content.ContextCompat.getColor(this, R.color.status_connected));
                if (tvStatusLabel != null) {
                    tvStatusLabel.setText(R.string.status_connected);
                    tvStatusLabel.setTextColor(
                            androidx.core.content.ContextCompat.getColor(this, R.color.status_connected));
                }
                if (layoutStatus != null)
                    layoutStatus.setBackgroundColor(Color.parseColor("#112211"));
            } else {
                if (statusDot != null) statusDot.setBackgroundColor(
                        androidx.core.content.ContextCompat.getColor(this, R.color.status_disconnected));
                if (tvStatusLabel != null) {
                    tvStatusLabel.setText(R.string.status_disconnected);
                    tvStatusLabel.setTextColor(
                            androidx.core.content.ContextCompat.getColor(this, R.color.status_disconnected));
                }
                if (layoutStatus != null)
                    layoutStatus.setBackgroundColor(Color.parseColor("#1A0A0A"));
                state = ProtocolState.IDLE;
                pendingFullDump = false;
                cancelTimeout();
            }
        });
    }

    // =========================================================================
    // USB SERIAL CALLBACKS
    // =========================================================================

    @Override
    public void onSerialConnect() {
        cacheProtocol();
        state = ProtocolState.PINGING;
        readStream = new ByteArrayOutputStream();
        serialManager.sendData(cachedProtocol.buildPingCommand());
        resetTimeout(3000);
        updateUIState(true);
        log("Puerto USB abierto. Ping enviado...");
    }

    @Override
    public void onSerialConnectError(Exception e) {
        log("Error de conexión: " + e.getMessage());
        runOnUiThread(() -> Toast.makeText(this, getString(R.string.toast_error_prefix) + e.getMessage(), Toast.LENGTH_LONG).show());
        updateUIState(false);
    }

    @Override
    public void onSerialRead(byte[] data) {
        if (data == null || data.length == 0) return;

        switch (state) {

            case PINGING: {
                if (readStream == null) readStream = new ByteArrayOutputStream();
                readStream.write(data, 0, data.length);
                String s = new String(readStream.toByteArray(), StandardCharsets.UTF_8);
                if (s.contains("PICMEM")) {
                    state = ProtocolState.IDLE;
                    cancelTimeout();
                    log("✓ Firmware: " + s.replace("\r", "").replace("\n", " ").trim());
                    runOnUiThread(() ->
                            Toast.makeText(this, R.string.toast_picmem_detected, Toast.LENGTH_SHORT).show());
                    updateUIState(true);
                }
                break;
            }

            case READING: {
                if (readStream == null) break;

                int expectedThisChunk = Math.min(READ_CHUNK, totalSize - currentAddress);

                for (byte b : data) {
                    int val = b & 0xFF;

                    // FIX: usar chunkBytesReceived como variable de instancia persistente
                    if (chunkBytesReceived == 0 && val == 0x58) {
                        state = ProtocolState.IDLE;
                        cancelTimeout();
                        final int addr = currentAddress;
                        log("✗ RESP_ERR en 0x" + Integer.toHexString(addr)
                                + ". Verifica chip y conexiones.");
                        runOnUiThread(() -> {
                            Toast.makeText(this, getString(R.string.toast_error_reading,
                                    Integer.toHexString(addr)), Toast.LENGTH_SHORT).show();
                            updateUIState(true);
                            hexHelper.dismiss();
                        });
                        return;
                    }

                    if (chunkBytesReceived < expectedThisChunk) {
                        readStream.write(b);
                        chunkBytesReceived++;

                    } else {
                        // Ya recibimos todos los bytes del chunk, esperamos RESP_END
                        if (val == 0x55) {
                            currentAddress += expectedThisChunk;
                            final int prog = currentAddress;
                            runOnUiThread(() -> hexHelper.updateProgress(prog));
                            hexHelper.renderThrottled(readStream.toByteArray());

                            if (currentAddress >= totalSize) {
                                finishRead();
                            } else {
                                requestNextReadChunk();
                            }
                            return;
                        } else {
                            Log.w(TAG, "Byte inesperado 0x" + Integer.toHexString(val)
                                    + " tras chunk, addr=0x" + Integer.toHexString(currentAddress));
                        }
                    }
                }
                resetTimeout(10000);
                break;
            }

            case WRITING: {
                for (byte b : data) {
                    if (b == 0x4B) {
                        int toNext   = cachedPageSize - (currentAddress % cachedPageSize);
                        int limit    = Math.min(toNext, MAX_WRITE_CHUNK);
                        int expected = Math.min(limit, writeDataBuffer.length - currentAddress);
                        currentAddress += expected;
                        final int prog = currentAddress;
                        runOnUiThread(() -> hexHelper.updateProgress(prog));

                        if (currentAddress >= writeDataBuffer.length) {
                            finishWrite();
                        } else {
                            sendNextWriteChunk();
                        }
                        return;

                    } else if (b == 0x58) {
                        state = ProtocolState.IDLE;
                        cancelTimeout();
                        log("✗ Error de escritura (NACK del dispositivo).");
                        runOnUiThread(() -> {
                            updateUIState(true);
                            hexHelper.dismiss();
                        });
                        return;
                    }
                }
                resetTimeout(10000);
                break;
            }

            case ERASING: {
                for (byte b : data) {
                    if (b == 0x4B) { finishErase(); return; }
                    if (b == 0x58) {
                        state = ProtocolState.IDLE;
                        cancelTimeout();
                        log("✗ Error Chip Erase (RESP_ERR).");
                        runOnUiThread(() -> {
                            Toast.makeText(this, R.string.toast_error_erasing, Toast.LENGTH_SHORT).show();
                            updateUIState(true);
                            hexHelper.dismiss();
                        });
                        return;
                    }
                }
                resetTimeout(300000);
                break;
            }

            case SCANNING_ID: {
                if (readStream == null) readStream = new ByteArrayOutputStream();

                if (cachedProtocol instanceof I2cProtocol) {
                    for (byte b : data) {
                        int val = b & 0xFF;
                        if (val == 0xFF) {
                            state = ProtocolState.IDLE;
                            cancelTimeout();
                            byte[] found = readStream.toByteArray();
                            StringBuilder sb = new StringBuilder("I2C Scan → ");
                            if (found.length == 0) sb.append("Sin dispositivos.");
                            else {
                                sb.append("Detectados: ");
                                for (byte a : found)
                                    sb.append(String.format("0x%02X ", a & 0xFF));
                            }
                            log(sb.toString());
                            updateUIState(true);
                            return;
                        }
                        if (val != 0x55 && val != 0x58) readStream.write(b);
                    }
                } else {
                    readStream.write(data, 0, data.length);
                    byte[] j = readStream.toByteArray();
                    if (j.length >= 3) {
                        state = ProtocolState.IDLE;
                        cancelTimeout();

                        if (pendingFullDump) {
                            startFullDumpAfterJedec(j[0], j[1], j[2]);
                        } else {
                            log(String.format("SPI Scan → JEDEC ID: %02X %02X %02X",
                                    j[0] & 0xFF, j[1] & 0xFF, j[2] & 0xFF));
                            autoSelectSpiModel(j[0], j[1], j[2]);
                            updateUIState(true);
                        }
                    }
                }
                break;
            }

            // ── SCANNING_BOTH_I2C — Fase 1: recibir resultado I2C Scan ──────
            case SCANNING_BOTH_I2C: {
                if (readStream == null) readStream = new ByteArrayOutputStream();
                for (byte b : data) {
                    int val = b & 0xFF;
                    if (val == 0xFF) {
                        cancelTimeout();
                        scanI2cAddresses = readStream.toByteArray();

                        StringBuilder sb = new StringBuilder("I2C Scan → ");
                        if (scanI2cAddresses.length == 0) sb.append("Sin dispositivos.");
                        else {
                            sb.append("Detectados: ");
                            for (byte a : scanI2cAddresses)
                                sb.append(String.format("0x%02X ", a & 0xFF));
                        }
                        log(sb.toString());

                        // Fase 2: ahora JEDEC SPI
                        state = ProtocolState.SCANNING_BOTH_SPI;
                        readStream = new ByteArrayOutputStream();
                        log("Leyendo JEDEC ID...");
                        serialManager.sendData(new byte[]{0x50, 0x4A});
                        resetTimeout(5000);
                        return;
                    }
                    if (val != 0x55 && val != 0x58) readStream.write(b);
                }
                break;
            }

            // ── SCANNING_BOTH_SPI — Fase 2: recibir JEDEC ID ────────────────
            case SCANNING_BOTH_SPI: {
                if (readStream == null) readStream = new ByteArrayOutputStream();
                readStream.write(data, 0, data.length);
                byte[] j = readStream.toByteArray();
                if (j.length >= 3) {
                    state = ProtocolState.IDLE;
                    cancelTimeout();
                    releaseWakeLock();

                    boolean jedecValid = (j[0] & 0xFF) != 0xFF && (j[0] & 0xFF) != 0x00
                            && (j[2] & 0xFF) >= 0x10 && (j[2] & 0xFF) <= 0x1C;

                    if (jedecValid) {
                        scanJedecId = j;
                        log(String.format("SPI Scan → JEDEC ID: %02X %02X %02X",
                                j[0] & 0xFF, j[1] & 0xFF, j[2] & 0xFF));
                    } else {
                        scanJedecId = null;
                        log(String.format("SPI Scan → JEDEC ID: %02X %02X %02X (no válido)",
                                j[0] & 0xFF, j[1] & 0xFF, j[2] & 0xFF));
                    }

                    // Decidir auto-selección
                    boolean hasI2c = scanI2cAddresses != null && scanI2cAddresses.length > 0;
                    boolean hasSpi = scanJedecId != null;

                    if (hasI2c && hasSpi) {
                        // Ambos detectados: mantener protocolo actual, seleccionar chip
                        int protoPos = spinnerProtocol.getSelectedItemPosition();
                        if (protoPos == 0) {
                            autoSelectI2cModel(scanI2cAddresses);
                        } else {
                            autoSelectSpiModel(scanJedecId[0], scanJedecId[1], scanJedecId[2]);
                        }
                        log("✓ Ambos buses detectados. Modelo auto-sugerido.");
                    } else if (hasI2c) {
                        // Solo I2C: cambiar a I2C si no estaba
                        runOnUiThread(() -> spinnerProtocol.setSelection(0));
                        autoSelectI2cModel(scanI2cAddresses);
                        log("✓ Modelo I2C auto-sugerido.");
                    } else if (hasSpi) {
                        // Solo SPI: cambiar a SPI si no estaba
                        runOnUiThread(() -> spinnerProtocol.setSelection(1));
                        autoSelectSpiModel(scanJedecId[0], scanJedecId[1], scanJedecId[2]);
                        log("✓ Modelo SPI Flash auto-sugerido.");
                    } else {
                        log("✗ No se detectaron chips I2C ni SPI.");
                    }

                    updateUIState(true);
                }
                break;
            }

            case FULL_DUMPING: {
                if (readStream == null) break;

                for (byte b : data) {
                    int val = b & 0xFF;

                    if (val == 0x58 && readStream.size() == 0) {
                        state = ProtocolState.IDLE;
                        cancelTimeout();
                        releaseWakeLock();
                        log("✗ Full Dump abortado: chip no detectado o JEDEC inválido.");
                        runOnUiThread(() -> {
                            updateUIState(true);
                            hexHelper.dismiss();
                        });
                        return;
                    }

                    if (val == 0x55 && readStream.size() >= totalSize) {
                        finishRead();
                        return;
                    }

                    if (readStream.size() < totalSize) {
                        readStream.write(b);
                        int sz = readStream.size();

                        if ((sz & 0xFF) == 0) {
                            final int prog = sz;
                            runOnUiThread(() -> hexHelper.updateProgress(prog));
                        }
                        if ((sz & 0xFFF) == 0) {
                            hexHelper.renderThrottled(readStream.toByteArray());
                        }
                    }
                }
                resetTimeout(5000);
                break;
            }

            default: break;
        }
    }

    @Override
    public void onSerialIoError(Exception e) {
        Log.e(TAG, "onSerialIoError", e);
        state = ProtocolState.IDLE;
        pendingFullDump = false;
        cancelTimeout();
        releaseWakeLock();
        log("Error I/O serial: " + e.getMessage());
        runOnUiThread(() -> {
            Toast.makeText(this, R.string.toast_serial_error, Toast.LENGTH_SHORT).show();
            updateUIState(false);
            hexHelper.dismiss();
        });
    }

    @Override
    public void onSerialDisconnect() {
        state = ProtocolState.IDLE;
        pendingFullDump = false;
        cancelTimeout();
        releaseWakeLock();
        log("Dispositivo desconectado.");
        runOnUiThread(() -> {
            Toast.makeText(this, R.string.toast_disconnected, Toast.LENGTH_SHORT).show();
            updateUIState(false);
            hexHelper.dismiss();
        });
    }

    // =========================================================================
    // MENÚ  ← sección actualizada con todos los ítems nuevos
    // =========================================================================

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem privacyItem = menu.findItem(R.id.action_privacy_options);
        if (privacyItem != null) {
            privacyItem.setVisible(ConsentManager.isPrivacyOptionsRequired());
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();

        // ── Diagramas de hardware ─────────────────────────────────────────
        if (id == R.id.action_pinout_pic) { openHardwareInfo(0); return true; }
        if (id == R.id.action_i2c_conn)  { openHardwareInfo(1); return true; }
        if (id == R.id.action_spi_conn)  { openHardwareInfo(2); return true; }

        // ── Firmware ──────────────────────────────────────────────────────
        if (id == R.id.action_firmware) {
            startActivity(new Intent(this, FirmwareActivity.class));
            return true;
        }

        // ── Política de privacidad ────────────────────────────────────────
        if (id == R.id.action_privacy) {
            startActivity(new Intent(this, PrivacyPolicyActivity.class));
            return true;
        }

        // ── Opciones de privacidad (UMP) ──────────────────────────────────
        if (id == R.id.action_privacy_options) {
            ConsentManager.showPrivacyOptionsForm(
                    this,
                    error -> {
                        if (error != null) {
                            Toast.makeText(
                                            this,
                                            getString(R.string.privacy_options_error),
                                            Toast.LENGTH_SHORT)
                                    .show();
                        }
                        onConsentChanged();
                    });
            return true;
        }

        // ── Acerca de ─────────────────────────────────────────────────────
        if (id == R.id.action_about) {
            startActivity(new Intent(this, AboutActivity.class));
            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    /** Abre el diagrama de hardware correspondiente */
    private void openHardwareInfo(int type) {
        startActivity(new Intent(this,
                com.mobincube.pronosticos_parley_copy.sc_55UCEB.ui.HardwareInfoActivity.class)
                .putExtra("type", type));
    }

    // =========================================================================
    // AUTO-SELECCIÓN DE CHIP
    // =========================================================================

    /**
     * Auto-selecciona el modelo I2C según las direcciones detectadas.
     * Direcciones en rango 0x50-0x57 indican 24Cxx con N bloques.
     * 1 dir → 24C01-24C128 (asumimos 24C128 = 16KB por defecto)
     * 2 dirs → 24C04 (512B)
     * 4 dirs → 24C08 (1KB)
     * 8 dirs → 24C16 (2KB)
     */
    private void autoSelectI2cModel(byte[] addresses) {
        if (addresses == null || addresses.length == 0) return;

        // Contar cuántas direcciones están en rango 0x50-0x57
        int eepromCount = 0;
        for (byte a : addresses) {
            int addr = a & 0xFF;
            if (addr >= 0x50 && addr <= 0x57) eepromCount++;
        }

        final int modelIndex;
        switch (eepromCount) {
            case 8:  modelIndex = 4; break;  // 24C16 (2KB) — 8 bloques
            case 4:  modelIndex = 3; break;  // 24C08 (1KB) — 4 bloques
            case 2:  modelIndex = 2; break;  // 24C04 (512B) — 2 bloques
            case 1:  modelIndex = 7; break;  // 24C128 (16KB) — suposición por defecto
            default:
                // Si hay 3, 5, 6 o 7 podría ser múltiples chips
                modelIndex = 7; // 24C128 por defecto
                break;
        }

        runOnUiThread(() -> {
            spinnerProtocol.setSelection(0);  // Asegurar I2C
            // Esperar a que el spinner de modelo se actualice
            mainHandler.postDelayed(() -> {
                if (modelIndex < spinnerModel.getCount()) {
                    spinnerModel.setSelection(modelIndex);
                }
            }, 100);
        });
    }

    /**
     * Auto-selecciona el modelo SPI según el JEDEC ID.
     * El byte de capacidad determina el tamaño: 2^cap bytes.
     * Mapeo a índices del spinner SPI (13-17 = Flash NOR).
     */
    private void autoSelectSpiModel(byte mfr, byte memType, byte cap) {
        int capVal = cap & 0xFF;
        if ((mfr & 0xFF) == 0xFF || (mfr & 0xFF) == 0x00 || capVal < 0x10 || capVal > 0x1C) {
            return;  // JEDEC inválido, no auto-seleccionar
        }

        // Mapeo capacity byte → índice del spinner SPI
        // 0x14 → 1MB → idx 13, 0x15 → 2MB → idx 14, ...
        final int modelIndex;
        switch (capVal) {
            case 0x14: modelIndex = 13; break;  // W25Q08 / GD25Q80 — 1 MB
            case 0x15: modelIndex = 14; break;  // W25Q16 — 2 MB
            case 0x16: modelIndex = 15; break;  // W25Q32 — 4 MB
            case 0x17: modelIndex = 16; break;  // W25Q64 — 8 MB
            case 0x18: modelIndex = 17; break;  // W25Q128 — 16 MB
            default:   modelIndex = -1; break;
        }

        if (modelIndex < 0) return;

        runOnUiThread(() -> {
            spinnerProtocol.setSelection(1);  // Asegurar SPI
            mainHandler.postDelayed(() -> {
                if (modelIndex < spinnerModel.getCount()) {
                    spinnerModel.setSelection(modelIndex);
                }
            }, 100);
        });
    }

    // =========================================================================
    // PUBLICIDAD (GOOGLE ADMOB)
    // =========================================================================

    private void initAds() {
        ConsentManager.requestConsent(this, canRequestAds -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            invalidateOptionsMenu();
            applyConsentState(canRequestAds);
        });
    }

    /** Inicializa o retira los anuncios según la decisión de privacidad. */
    private void applyConsentState(boolean canRequestAds) {
        if (canRequestAds) {
            MobileAds.initialize(this, initializationStatus -> {
                Log.d(TAG, "AdMob SDK inicializado correctamente.");
                runOnUiThread(() -> {
                    loadBannerAd();
                    loadNativeAd();
                });
            });
        } else {
            destroyAds();
        }
    }

    /** Reaplica el estado tras cambiar las opciones de privacidad. */
    public void onConsentChanged() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        invalidateOptionsMenu();
        applyConsentState(ConsentManager.canRequestAds());
    }

    private void destroyAds() {
        if (adViewBanner != null) {
            adViewBanner.destroy();
            adViewBanner = null;
        }
        bannerLoaded = false;
        if (bannerContainer != null) {
            bannerContainer.removeAllViews();
            bannerContainer.setVisibility(View.GONE);
        }
        if (currentNativeAd != null) {
            currentNativeAd.destroy();
            currentNativeAd = null;
        }
        if (nativeAdCard != null) {
            nativeAdCard.setVisibility(View.GONE);
        }
        currentInterstitialAd = null;
        interstitialLoadedAt = 0;
        interstitialLoading = false;
    }

    // =========================================================================
    // INTERSTITIAL "TerminacionProceso"
    // =========================================================================

    /**
     * Precarga el interstitial al iniciar una operación larga. Así el anuncio
     * está listo cuando el proceso termina, sin bloquear ni dejar cargas
     * desperdiciadas de sesiones anteriores.
     */
    private void preloadInterstitialAd() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (!ConsentManager.canRequestAds()) {
            return;
        }
        if (interstitialLoading || isInterstitialFresh()) {
            return;
        }

        interstitialLoading = true;
        InterstitialAd.load(
                this,
                INTERSTITIAL_AD_UNIT_ID,
                new AdRequest.Builder().build(),
                new InterstitialAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull InterstitialAd interstitialAd) {
                        currentInterstitialAd = interstitialAd;
                        interstitialLoadedAt = System.currentTimeMillis();
                        interstitialLoading = false;
                        Log.d(TAG, "AdMob Interstitial cargado.");
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError adError) {
                        currentInterstitialAd = null;
                        interstitialLoadedAt = 0;
                        interstitialLoading = false;
                        Log.w(TAG, "AdMob Interstitial fallo al cargar: Código="
                                + adError.getCode() + ", Mensaje=" + adError.getMessage());
                    }
                });
    }

    private boolean isInterstitialFresh() {
        return currentInterstitialAd != null
                && interstitialLoadedAt > 0
                && System.currentTimeMillis() - interstitialLoadedAt < INTERSTITIAL_TTL_MS;
    }

    private boolean canShowInterstitialNow() {
        return ConsentManager.canRequestAds()
                && isInterstitialFresh()
                && System.currentTimeMillis() - lastInterstitialShownAt
                        >= INTERSTITIAL_COOLDOWN_MS;
    }

    /**
     * Se llama al terminar una operación. Espera un instante para que el
     * usuario vea el resultado y luego muestra el anuncio si ya está listo.
     */
    private void maybeShowInterstitialOnProcessEnd() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        mainHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (canShowInterstitialNow()) {
                showInterstitialIfAvailable();
            } else {
                preloadInterstitialAd();
            }
        }, 600);
    }

    private boolean showInterstitialIfAvailable() {
        if (isFinishing() || isDestroyed() || !canShowInterstitialNow()) {
            return false;
        }

        final InterstitialAd ad = currentInterstitialAd;
        currentInterstitialAd = null;
        interstitialLoadedAt = 0;
        lastInterstitialShownAt = System.currentTimeMillis();

        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdDismissedFullScreenContent() {
                restoreBannerAfterFullScreen();
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                Log.w(TAG, "Fallo al mostrar Interstitial: " + adError.getMessage());
                restoreBannerAfterFullScreen();
            }
        });

        // El banner no debe quedar detrás de la pantalla completa.
        if (bannerContainer != null) {
            bannerContainer.setVisibility(View.GONE);
        }
        ad.show(this);
        return true;
    }

    private void restoreBannerAfterFullScreen() {
        if (bannerContainer != null
                && adViewBanner != null
                && bannerLoaded
                && ConsentManager.canRequestAds()) {
            bannerContainer.setVisibility(View.VISIBLE);
        }
    }

    private void loadBannerAd() {
        if (bannerContainer == null) return;
        try {
            if (adViewBanner != null) {
                adViewBanner.destroy();
                bannerContainer.removeAllViews();
            }

            adViewBanner = new AdView(this);
            adViewBanner.setAdUnitId("ca-app-pub-5141499161332805/7125155396");
            adViewBanner.setAdSize(getAdaptiveBannerAdSize());

            adViewBanner.setAdListener(new AdListener() {
                @Override
                public void onAdLoaded() {
                    super.onAdLoaded();
                    bannerLoaded = true;
                    Log.d(TAG, "AdMob Banner cargado exitosamente.");
                    bannerContainer.setVisibility(View.VISIBLE);
                }

                @Override
                public void onAdFailedToLoad(@NonNull LoadAdError adError) {
                    super.onAdFailedToLoad(adError);
                    bannerLoaded = false;
                    Log.e(TAG, "AdMob Banner fallo al cargar: Código=" + adError.getCode()
                            + " (" + getAdMobErrorMessage(adError.getCode()) + ")"
                            + ", Mensaje=" + adError.getMessage()
                            + ", Domain=" + adError.getDomain()
                            + ", ResponseInfo=" + adError.getResponseInfo());
                }
            });

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
            );
            bannerContainer.addView(adViewBanner, lp);

            AdRequest bannerRequest = new AdRequest.Builder().build();
            adViewBanner.loadAd(bannerRequest);
        } catch (Exception e) {
            Log.e(TAG, "Error inicializando Banner AdMob: " + e.getMessage(), e);
        }
    }

    /**
     * Tamaño adaptativo anclado al ancho real de la pantalla.
     *
     * <p>Antes se usaba {@link AdSize#BANNER} (320x50 fijo) y el contenedor
     * quedaba centrado con franjas laterales. Con el tamaño adaptativo el
     * bloque ocupa todo el ancho disponible, como en PIC k150.</p>
     */
    private AdSize getAdaptiveBannerAdSize() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int widthPixels = dm.widthPixels;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                widthPixels = getWindowManager().getCurrentWindowMetrics().getBounds().width();
            }
            int widthDp = (int) (widthPixels / dm.density);
            return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, widthDp);
        } catch (RuntimeException e) {
            Log.w(TAG, "Banner adaptativo no disponible: " + e.getMessage());
            return AdSize.BANNER;
        }
    }

    private void loadNativeAd() {
        if (nativeAdView == null || nativeAdCard == null) return;

        AdLoader adLoader = new AdLoader.Builder(this, "ca-app-pub-5141499161332805/7975202632")
                .forNativeAd(nativeAd -> {
                    if (isDestroyed() || isFinishing()) {
                        nativeAd.destroy();
                        return;
                    }
                    if (currentNativeAd != null) {
                        currentNativeAd.destroy();
                    }
                    currentNativeAd = nativeAd;
                    populateNativeAdView(nativeAd, nativeAdView);
                    nativeAdCard.setVisibility(View.VISIBLE);
                })
                .withAdListener(new AdListener() {
                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError adError) {
                        Log.e(TAG, "AdMob Nativo fallo al cargar: Código=" + adError.getCode()
                                + " (" + getAdMobErrorMessage(adError.getCode()) + ")"
                                + ", Mensaje=" + adError.getMessage());
                        nativeAdCard.setVisibility(View.GONE);
                    }
                })
                .withNativeAdOptions(new NativeAdOptions.Builder().build())
                .build();

        adLoader.loadAd(new AdRequest.Builder().build());
    }

    private String getAdMobErrorMessage(int code) {
        switch (code) {
            case AdRequest.ERROR_CODE_INTERNAL_ERROR:
                return "ERROR_CODE_INTERNAL_ERROR (Error interno del servidor AdMob)";
            case AdRequest.ERROR_CODE_INVALID_REQUEST:
                return "ERROR_CODE_INVALID_REQUEST (Petición inválida o Ad Unit ID no reconocido)";
            case AdRequest.ERROR_CODE_NETWORK_ERROR:
                return "ERROR_CODE_NETWORK_ERROR (Problema de conexión o red)";
            case AdRequest.ERROR_CODE_NO_FILL:
                return "ERROR_CODE_NO_FILL (Sin inventario / Unidad nueva o pendiente de indexar en Google AdMob)";
            default:
                return "CODIGO_" + code;
        }
    }

    private void populateNativeAdView(NativeAd nativeAd, NativeAdView adView) {
        TextView headlineView = adView.findViewById(R.id.ad_headline);
        TextView bodyView = adView.findViewById(R.id.ad_body);
        Button ctaView = adView.findViewById(R.id.ad_call_to_action);
        ImageView iconView = adView.findViewById(R.id.ad_app_icon);
        TextView advertiserView = adView.findViewById(R.id.ad_advertiser);

        adView.setHeadlineView(headlineView);
        adView.setBodyView(bodyView);
        adView.setCallToActionView(ctaView);
        adView.setIconView(iconView);
        adView.setAdvertiserView(advertiserView);

        if (headlineView != null) {
            headlineView.setText(nativeAd.getHeadline());
        }

        if (bodyView != null) {
            if (nativeAd.getBody() == null) {
                bodyView.setVisibility(View.GONE);
            } else {
                bodyView.setVisibility(View.VISIBLE);
                bodyView.setText(nativeAd.getBody());
            }
        }

        if (ctaView != null) {
            if (nativeAd.getCallToAction() == null) {
                ctaView.setVisibility(View.INVISIBLE);
            } else {
                ctaView.setVisibility(View.VISIBLE);
                ctaView.setText(nativeAd.getCallToAction());
            }
        }

        if (iconView != null) {
            if (nativeAd.getIcon() == null || nativeAd.getIcon().getDrawable() == null) {
                iconView.setVisibility(View.GONE);
            } else {
                iconView.setImageDrawable(nativeAd.getIcon().getDrawable());
                iconView.setVisibility(View.VISIBLE);
            }
        }

        if (advertiserView != null) {
            if (nativeAd.getAdvertiser() == null) {
                advertiserView.setVisibility(View.GONE);
            } else {
                advertiserView.setText(nativeAd.getAdvertiser());
                advertiserView.setVisibility(View.VISIBLE);
            }
        }

        adView.setNativeAd(nativeAd);
    }

    /**
     * Aplica los insets de ventana manteniendo la barra superior pegada al borde
     * físico de la pantalla (igual que PIC k150).
     *
     * El borde superior NO se rellena: el modo inmersivo oculta la barra de
     * estado y el toolbar debe cubrir todo el ancho con un único color. Solo se
     * respetan los laterales (recorte de cámara en horizontal) y el inferior.
     */
    private void aplicarWindowInsets(View vistaPrincipal) {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(vistaPrincipal, (v, windowInsets) -> {
            androidx.core.graphics.Insets barras;
            androidx.core.graphics.Insets recorte;
            try {
                barras = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
                recorte = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            } catch (Throwable t) {
                barras = androidx.core.graphics.Insets.NONE;
                recorte = androidx.core.graphics.Insets.NONE;
            }
            v.setPadding(
                    Math.max(barras.left, recorte.left),
                    0,
                    Math.max(barras.right, recorte.right),
                    barras.bottom);
            return windowInsets;
        });
    }

    /** Oculta las barras del sistema en modo inmersivo, igual que PIC k150. */
    private void ocultarBarrasSistema() {
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            try {
                controller.hide(WindowInsetsCompat.Type.systemBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.setAppearanceLightStatusBars(false);
                controller.setAppearanceLightNavigationBars(false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            ocultarBarrasSistema();
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        ocultarBarrasSistema();
        return super.onKeyUp(keyCode, event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ocultarBarrasSistema();
        if (adViewBanner != null) {
            adViewBanner.resume();
        }
    }

    @Override
    protected void onPause() {
        if (adViewBanner != null) {
            adViewBanner.pause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (adViewBanner != null) {
            adViewBanner.destroy();
        }
        if (bannerContainer != null) {
            bannerContainer.removeAllViews();
        }
        if (currentNativeAd != null) {
            currentNativeAd.destroy();
        }
        currentInterstitialAd = null;
        super.onDestroy();
        releaseWakeLock();
        serialManager.cleanup();
        mainHandler.removeCallbacksAndMessages(null);
        bgExecutor.shutdownNow();
    }
}
