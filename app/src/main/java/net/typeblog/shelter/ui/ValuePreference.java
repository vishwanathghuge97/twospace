package net.typeblog.shelter.ui;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import net.typeblog.shelter.R;

/**
 * Settings row with an optional helper summary under the title, a short value
 * aligned to the right, and a chevron when the row is clickable.
 */
public class ValuePreference extends Preference {
    private CharSequence mValue = null;

    public ValuePreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ValuePreference(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setValue(CharSequence value) {
        mValue = value;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);

        TextView valueView = (TextView) holder.findViewById(R.id.ts_pref_value);
        if (valueView != null) {
            if (TextUtils.isEmpty(mValue)) {
                valueView.setVisibility(View.GONE);
            } else {
                valueView.setText(mValue);
                valueView.setVisibility(View.VISIBLE);
            }
        }

        View chevron = holder.findViewById(R.id.ts_pref_chevron);
        if (chevron != null) {
            chevron.setVisibility(getOnPreferenceClickListener() != null ? View.VISIBLE : View.GONE);
        }
    }
}
