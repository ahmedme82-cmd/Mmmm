
                    views.setViewVisibility(R.id.widgetKarah, View.VISIBLE);
                } else {
                    views.setViewVisibility(R.id.widgetKarah, View.GONE);
                }
            }
        } catch (Exception e) {
            views.setTextViewText(R.id.widgetCountdown, "تعذر قراءة البيانات");
        }

        mgr.updateAppWidget(id, views);
    }
}
