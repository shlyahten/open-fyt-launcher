package com.syu.ipc;

/** Колбэк состояния модуля FYT. Один метод => transaction code 1. */
interface IModuleCallback {
    void onChange(int code, in int[] ints, in float[] floats, in String[] strs);
}
