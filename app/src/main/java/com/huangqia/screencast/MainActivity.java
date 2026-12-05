package com.huangqia.screencast;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_PROJECTION = 1001;
    private MediaProjectionManager mpm;
    private EditText channelInput;
    private Button startBtn;
    private TextView status;
    private boolean running = false;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        channelInput = findViewById(R.id.channel);
        startBtn = findViewById(R.id.btn_start);
        status = findViewById(R.id.status);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
        }

        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) {
                    stopCast();
                } else {
                    startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
                }
            }
        });

        status.setText("待机 · 通道 " + currentChannel());
    }

    private String currentChannel() {
        String c = channelInput.getText().toString().trim();
        return TextUtils.isEmpty(c) ? "0813" : c;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode != Activity.RESULT_OK || data == null) {
            status.setText("你取消了屏幕共享授权");
            return;
        }
        Intent svc = new Intent(this, CastService.class);
        svc.setAction(CastService.ACTION_START);
        svc.putExtra(CastService.EXTRA_CODE, resultCode);
        svc.putExtra(CastService.EXTRA_DATA, data);
        svc.putExtra(CastService.EXTRA_CHANNEL, currentChannel());
        ContextCompat.startForegroundService(this, svc);
        running = true;
        startBtn.setText("停止共享");
        status.setText("共享中 · 通道 " + currentChannel());
    }

    private void stopCast() {
        Intent svc = new Intent(this, CastService.class);
        svc.setAction(CastService.ACTION_STOP);
        startService(svc);
        running = false;
        startBtn.setText("开始共享");
        status.setText("已停止 · 通道 " + currentChannel());
    }
}
