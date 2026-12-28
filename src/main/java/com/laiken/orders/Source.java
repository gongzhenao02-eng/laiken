package com.laiken.orders;

import java.util.List;

record Source(String text, String sheet, List<String> images) {
    @Override
    public String toString() {
        return "Source[images=" + images.size() + "]";
    }
}
