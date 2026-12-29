package org.schabi.newpipe.info_list.holder;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.ImageButton;

import androidx.annotation.Nullable;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.info_list.InfoItemBuilder;
import org.schabi.newpipe.local.history.HistoryRecordManager;

import java.util.function.Consumer;

/**
 * Full-width elevated music card with subtle GPU 3D tilt and quick download action.
 */
public class StreamCardInfoItemHolder extends StreamInfoItemHolder {

    private static final float CAMERA_DISTANCE_DP = 1400f;
    private static final float RESTING_TILT_Y = 1.4f;
    private static final float RESTING_TILT_X = 1.0f;

    @Nullable
    private final ImageButton itemDownloadButton;

    @SuppressLint("ClickableViewAccessibility")
    public StreamCardInfoItemHolder(final InfoItemBuilder infoItemBuilder, final ViewGroup parent) {
        super(infoItemBuilder, R.layout.list_stream_card_item, parent);
        itemDownloadButton = itemView.findViewById(R.id.itemDownloadButton);

        final float density = itemView.getResources().getDisplayMetrics().density;
        itemView.setCameraDistance(CAMERA_DISTANCE_DP * density);

        // Smooth touch press feedback that preserves RecyclerView scrolling
        itemView.setOnTouchListener((v, event) -> {
            final int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate()
                        .scaleX(0.985f)
                        .scaleY(0.985f)
                        .rotationX(0f)
                        .rotationY(0f)
                        .setDuration(110)
                        .start();
            } else if (action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL) {
                final float targetY = getRestingTiltY();
                v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotationX(RESTING_TILT_X)
                        .rotationY(targetY)
                        .setDuration(180)
                        .start();
            }
            return false;
        });
    }

    private float getRestingTiltY() {
        final int pos = getBindingAdapterPosition();
        if (pos < 0) {
            return RESTING_TILT_Y;
        }
        return (pos % 2 == 0) ? RESTING_TILT_Y : -RESTING_TILT_Y;
    }

    @Override
    public void updateFromItem(final InfoItem infoItem,
                               final HistoryRecordManager historyRecordManager) {
        super.updateFromItem(infoItem, historyRecordManager);

        itemView.animate().cancel();
        itemView.setScaleX(1f);
        itemView.setScaleY(1f);
        itemView.setRotationX(RESTING_TILT_X);
        itemView.setRotationY(getRestingTiltY());

        if (!(infoItem instanceof StreamInfoItem) || itemDownloadButton == null) {
            return;
        }
        final StreamInfoItem item = (StreamInfoItem) infoItem;
        itemDownloadButton.setOnClickListener(v -> {
            final Consumer<StreamInfoItem> listener = itemBuilder.getOnStreamDownloadListener();
            if (listener != null) {
                listener.accept(item);
            }
        });
    }
}
