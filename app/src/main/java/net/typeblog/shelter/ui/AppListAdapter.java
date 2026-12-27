package net.typeblog.shelter.ui;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import net.typeblog.shelter.R;
import net.typeblog.shelter.services.ILoadIconCallback;
import net.typeblog.shelter.services.IShelterService;
import net.typeblog.shelter.util.ApplicationInfoWrapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class AppListAdapter extends RecyclerView.Adapter<AppListAdapter.ViewHolder> {
    class ViewHolder extends RecyclerView.ViewHolder {
        private ImageView mIcon;
        private TextView mTitle;
        private TextView mPausedChip;
        int mIndex = -1;

        ViewHolder(View view) {
            super(view);
            mIcon = view.findViewById(R.id.list_app_icon);
            mTitle = view.findViewById(R.id.list_app_title);
            mPausedChip = view.findViewById(R.id.list_app_paused_chip);
            view.setOnClickListener((v) -> onClick());
        }

        void onClick() {
            if (mIndex < 0 || mIndex >= mList.size()) return;
            if (mAppActionHandler != null) {
                mAppActionHandler.onAppAction(mList.get(mIndex));
            }
        }

        void setIndex(final int index) {
            mIndex = index;

            if (mIndex >= 0) {
                ApplicationInfoWrapper info = mList.get(mIndex);
                mTitle.setText(info.getLabel());
                if (info.isHidden()) {
                    mPausedChip.setVisibility(View.VISIBLE);
                    itemView.setContentDescription(mTitle.getContext()
                            .getString(R.string.list_item_disabled, info.getLabel()));
                } else {
                    mPausedChip.setVisibility(View.GONE);
                    itemView.setContentDescription(null);
                }

                // Load the application icon from cache
                // or populate the cache through the service
                if (mIconCache.containsKey(info.getPackageName())) {
                    mIcon.setImageBitmap(mIconCache.get(info.getPackageName()));
                } else {
                    mIcon.setImageDrawable(mDefaultIcon);

                    try {
                        mService.loadIcon(info, new ILoadIconCallback.Stub() {
                            @Override
                            public void callback(Bitmap icon) {
                                if (icon == null) return;
                                if (index == mIndex) {
                                    mHandler.post(() -> {
                                        if (index == mIndex) mIcon.setImageBitmap(icon);
                                    });
                                }

                                synchronized (AppListAdapter.class) {
                                    mIconCache.put(info.getPackageName(), icon);
                                }
                            }
                        });
                    } catch (RemoteException | RuntimeException e) {
                        // Keep the default icon; the list stays usable.
                    }
                }
            }
        }
    }

    interface AppActionHandler {
        void onAppAction(ApplicationInfoWrapper info);
    }

    interface EmptyChangedListener {
        void onEmptyChanged();
    }

    // The ORIGINAL list of applications without filtering
    private List<ApplicationInfoWrapper> mOrigList = new ArrayList<>();
    // The list of applications that is ACTUALLY displayed
    // (after filtering by search query if applicable)
    private List<ApplicationInfoWrapper> mList = new ArrayList<>();
    private String mSearchQuery = null;
    private IShelterService mService;
    private Drawable mDefaultIcon;
    private Map<String, Bitmap> mIconCache = new HashMap<>();
    private AppActionHandler mAppActionHandler = null;
    private EmptyChangedListener mEmptyChangedListener = null;
    private Handler mHandler = new Handler(Looper.getMainLooper());

    AppListAdapter(IShelterService service, Drawable defaultIcon) {
        mService = service;
        mDefaultIcon = defaultIcon;
    }

    // The fragment re-resolves the current profile service after the host
    // activity rebinds (e.g. after process death); keep the adapter in sync.
    void setService(IShelterService service) {
        mService = service;
    }

    void setAppActionHandler(AppActionHandler handler) {
        mAppActionHandler = handler;
    }

    void setOnEmptyChangedListener(EmptyChangedListener listener) {
        mEmptyChangedListener = listener;
    }

    String getSearchQuery() {
        return mSearchQuery;
    }

    int getTotalCount() {
        return mOrigList.size();
    }

    ApplicationInfoWrapper getItem(int position) {
        return mList.get(position);
    }

    ApplicationInfoWrapper getOrigItem(int position) {
        return mOrigList.get(position);
    }

    void setData(List<ApplicationInfoWrapper> apps) {
        mOrigList.clear();
        mList.clear();
        mIconCache.clear();
        mOrigList.addAll(apps);
        notifyChange();
    }

    // null = clear search query
    void setSearchQuery(String query) {
        mSearchQuery = query;
        notifyChange();
    }

    // Call this on ACTUAL data set change and/or search query change
    private void notifyChange() {
        mList.clear();
        if (mSearchQuery == null) {
            // No search query, do not filter
            mList.addAll(mOrigList);
        } else {
            // Filter by search query
            mList.addAll(mOrigList.stream()
                    .filter((app) ->
                            app.getPackageName().toLowerCase().contains(mSearchQuery)
                                    || app.getLabel().toLowerCase().contains(mSearchQuery))
                    .collect(Collectors.toList()));
        }
        notifyDataSetChanged();
        if (mEmptyChangedListener != null) {
            mEmptyChangedListener.onEmptyChanged();
        }
    }

    @Override
    public int getItemCount() {
        return mList.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup viewGroup, int i) {
        LayoutInflater inflater = LayoutInflater.from(viewGroup.getContext());
        View view = inflater.inflate(R.layout.app_list_item, viewGroup, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder viewHolder, int i) {
        viewHolder.setIndex(i);
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        super.onViewRecycled(holder);
        holder.setIndex(-1);
    }
}
