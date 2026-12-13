package com.syu.ipc;

/**
 * ВАЖНО (UIS7862A / Teyes, Android 10): классы com.syu.ipc.* вшиты в
 * /system/framework/framework.jar (boot classpath) и имеют приоритет над
 * классами APK. Реальный системный интерфейс объявляет ЕДИНСТВЕННЫЙ метод
 * update(int, int[], float[], String[]) с transaction code 1.
 * Имя update (а не onChange) критично: реализации в APK должны переопределять
 * именно системный абстрактный метод, иначе Binder-поток падает с
 * java.lang.AbstractMethodError.
 */
interface IModuleCallback {
    void update(int code, in int[] ints, in float[] floats, in String[] strs);
}
