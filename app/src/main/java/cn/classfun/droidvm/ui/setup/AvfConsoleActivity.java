// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright DroidVM contributors
// Additional permissions apply; see ADDITIONAL-PERMISSIONS in the repository root.
package cn.classfun.droidvm.ui.setup;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.classfun.droidvm.R;
import cn.classfun.droidvm.lib.data.XringO3;
import cn.classfun.droidvm.lib.ui.ImeInsetsExempt;

/** A line console for the guest launched by scripts/o3_avf.py over authorized ADB. */
public final class AvfConsoleActivity extends AppCompatActivity implements ImeInsetsExempt {
    private static final int HISTORY = 32768;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile LocalServerSocket listener;
    private volatile LocalSocket guest;
    private volatile boolean closed;
    private TextView output;
    private TextView status;
    private ScrollView scroll;
    private EditText input;
    private Button send;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!XringO3.isCurrent()) {
            finish();
            return;
        }
        setContentView(R.layout.activity_avf_console);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        findViewById(R.id.avf_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var padding = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                | WindowInsets.Type.displayCutout());
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
            return insets;
        });
        output = findViewById(R.id.avf_output);
        output.setText("", TextView.BufferType.EDITABLE);
        status = findViewById(R.id.avf_status);
        scroll = findViewById(R.id.avf_scroll);
        input = findViewById(R.id.avf_input);
        send = findViewById(R.id.avf_send);
        send.setOnClickListener(v -> submit());
        input.setOnEditorActionListener((v, id, event) -> {
            if (id == EditorInfo.IME_ACTION_SEND) {
                submit();
                return true;
            }
            if (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) submit();
            return true;
        });
        new Thread(this::listen, "avf-console").start();
    }

    private void submit() {
        LocalSocket socket = guest;
        if (socket == null || closed) return;
        String line = input.getText().toString();
        input.setText("");
        writer.execute(() -> {
            if (socket != guest) return;
            try {
                var stream = socket.getOutputStream();
                stream.write(line.getBytes(StandardCharsets.UTF_8));
                stream.write('\n');
                stream.flush();
            } catch (IOException e) {
                closeSocket(socket);
            }
        });
    }

    private void showState(int message, boolean writable) {
        runOnUiThread(() -> {
            if (closed) return;
            status.setText(message);
            input.setEnabled(writable);
            send.setEnabled(writable);
        });
    }

    private void listen() {
        try (LocalServerSocket server = new LocalServerSocket("cn.classfun.droidvm.o3.console")) {
            listener = server;
            while (!closed) {
                LocalSocket incoming = server.accept();
                try (LocalSocket socket = incoming) {
                    // adbd forwards the byte stream as shell (root on debug builds).
                    int uid = socket.getPeerCredentials().getUid();
                    if (closed || (uid != 2000 && uid != 0)) continue;
                    guest = socket;
                    if (closed) break;
                    socket.getOutputStream().write("DroidVM-O3/1\n".getBytes(StandardCharsets.US_ASCII));
                    showState(R.string.avf_connected, true);
                    var reader = new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8);
                    char[] buffer = new char[2048];
                    int count;
                    while (!closed && (count = reader.read(buffer)) != -1) {
                        String text = new String(buffer, 0, count);
                        runOnUiThread(() -> {
                            if (closed) return;
                            output.append(text);
                            if (output.length() > HISTORY)
                                output.getEditableText().delete(0, output.length() - HISTORY);
                            scroll.post(() -> scroll.scrollTo(0, output.getBottom()));
                        });
                    }
                } catch (IOException e) {
                    if (closed) break;
                } finally {
                    guest = null;
                    showState(R.string.avf_wait, false);
                }
            }
        } catch (IOException e) {
            showState(R.string.avf_failed, false);
        }
    }

    private static void closeSocket(java.io.Closeable socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        closed = true;
        // Closing a descriptor alone leaves a blocking accept/read alive on Linux.
        LocalServerSocket server = listener;
        if (server != null) {
            try {
                var fd = server.getFileDescriptor();
                if (fd != null) Os.shutdown(fd, OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
                // The listener thread may have already finished.
            }
            closeSocket(server);
        }
        LocalSocket socket = guest;
        if (socket != null) {
            try {
                socket.shutdownInput();
            } catch (IOException ignored) {
                // Peer disconnected during teardown.
            }
            closeSocket(socket);
        }
        writer.shutdownNow();
        super.onDestroy();
    }
}
