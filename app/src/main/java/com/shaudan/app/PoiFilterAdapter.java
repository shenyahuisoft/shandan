package com.shaudan.app;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 可模糊搜索的标记地点适配器：按名称/归一化名称/区县包含匹配。 */
final class PoiFilterAdapter extends ArrayAdapter<Poi> implements Filterable {

    private final List<Poi> allItems;

    PoiFilterAdapter(Context context, List<Poi> items) {
        super(context, 0, items);
        allItems = new ArrayList<>(items);
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        TextView tv = (TextView) (convertView != null ? convertView
                : new TextView(getContext()));
        tv.setTextSize(15);
        tv.setPadding(dp(getContext(), 8), dp(getContext(), 8),
                dp(getContext(), 8), dp(getContext(), 8));
        Poi poi = getItem(position);
        String region = poi.regionLabel();
        tv.setText(region.isEmpty() ? poi.name : poi.name + "（" + region + "）");
        return tv;
    }

    @Override
    public Filter getFilter() {
        return new Filter() {
            @Override
            protected FilterResults performFiltering(CharSequence constraint) {
                String keyword = constraint == null ? "" : constraint.toString().trim();
                String lower = keyword.toLowerCase(Locale.ROOT);
                String norm = GeoMath.normalizeName(keyword).toLowerCase(Locale.ROOT);
                FilterResults results = new FilterResults();
                List<Poi> filtered = new ArrayList<>();
                for (Poi poi : allItems) {
                    if (matches(poi, lower, norm)) {
                        filtered.add(poi);
                    }
                }
                results.values = filtered;
                results.count = filtered.size();
                return results;
            }

            @Override
            protected void publishResults(CharSequence constraint, FilterResults results) {
                clear();
                if (results.values != null) {
                    for (Object poi : (List<?>) results.values) {
                        add((Poi) poi);
                    }
                }
                notifyDataSetChanged();
            }
        };
    }

    private boolean matches(Poi poi, String lower, String norm) {
        if (poi.name != null && poi.name.toLowerCase(Locale.ROOT).contains(lower)) {
            return true;
        }
        if (!norm.isEmpty()) {
            String normName = GeoMath.normalizeName(poi.name).toLowerCase(Locale.ROOT);
            if (normName.contains(norm)) {
                return true;
            }
        }
        String region = poi.regionLabel();
        return region != null && region.toLowerCase(Locale.ROOT).contains(lower);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
