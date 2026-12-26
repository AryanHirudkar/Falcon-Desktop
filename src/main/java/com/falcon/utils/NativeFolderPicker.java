package com.falcon.utils;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Guid.CLSID;
import com.sun.jna.platform.win32.Guid.IID;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.platform.win32.WinDef.DWORDByReference;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinNT.HRESULT;
import com.sun.jna.platform.win32.COM.Unknown;
import com.sun.jna.ptr.PointerByReference;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.io.File;

/**
 * Provides access to the modern Windows 11 native IFileOpenDialog
 * configured strictly for folder selection (FOS_PICKFOLDERS).
 */
public class NativeFolderPicker {

    private static final int CLSCTX_ALL = 23;
    private static final int FOS_PICKFOLDERS = 0x20;
    private static final int FOS_FORCEFILESYSTEM = 0x40;
    private static final int SIGDN_FILESYSPATH = 0x80058000;

    public static class IFileDialog extends Unknown {
        public IFileDialog(Pointer pvInstance) { super(pvInstance); }
        public HRESULT Show(HWND hwndOwner) {
            return (HRESULT) _invokeNativeObject(3, new Object[]{this.getPointer(), hwndOwner}, HRESULT.class);
        }
        public HRESULT SetOptions(int fos) {
            return (HRESULT) _invokeNativeObject(9, new Object[]{this.getPointer(), fos}, HRESULT.class);
        }
        public HRESULT GetOptions(DWORDByReference pfos) {
            return (HRESULT) _invokeNativeObject(10, new Object[]{this.getPointer(), pfos}, HRESULT.class);
        }
        public HRESULT GetResult(PointerByReference ppsi) {
            return (HRESULT) _invokeNativeObject(20, new Object[]{this.getPointer(), ppsi}, HRESULT.class);
        }
    }

    public static class IShellItem extends Unknown {
        public IShellItem(Pointer pvInstance) { super(pvInstance); }
        public HRESULT GetDisplayName(int sigdnName, PointerByReference ppszName) {
            return (HRESULT) _invokeNativeObject(5, new Object[]{this.getPointer(), sigdnName, ppszName}, HRESULT.class);
        }
    }

    /**
     * Opens the native Windows folder picker dialog.
     * Falls back to the custom Falcon dialog on non-Windows OS or if COM fails.
     */
    public static File pickFolder(Component parent) {
        if (!System.getProperty("os.name").toLowerCase().contains("win")) {
            return fallback(parent);
        }

        Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_APARTMENTTHREADED);
        try {
            PointerByReference pbr = new PointerByReference();
            HRESULT hr = Ole32.INSTANCE.CoCreateInstance(
                new CLSID("DC1C5A9C-E88A-4dde-A5A1-60F82A20AEF7"), // CLSID_FileOpenDialog
                Pointer.NULL,
                CLSCTX_ALL,
                new IID("d57c7288-d4ad-4768-be02-9d969532d960"),   // IID_IFileOpenDialog
                pbr
            );

            if (hr.intValue() != 0) {
                return fallback(parent);
            }

            IFileDialog dialog = new IFileDialog(pbr.getValue());
            try {
                DWORDByReference flags = new DWORDByReference();
                dialog.GetOptions(flags);
                dialog.SetOptions(flags.getValue().intValue() | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM);

                HWND hwndOwner = null;
                if (parent != null) {
                    Window window = SwingUtilities.getWindowAncestor(parent);
                    if (window != null) {
                        hwndOwner = new HWND(Native.getWindowPointer(window));
                    }
                }

                hr = dialog.Show(hwndOwner);
                if (hr.intValue() != 0) {
                    // Cancelled or error
                    return null;
                }

                PointerByReference ppsi = new PointerByReference();
                hr = dialog.GetResult(ppsi);
                if (hr.intValue() == 0) {
                    IShellItem item = new IShellItem(ppsi.getValue());
                    try {
                        PointerByReference ppszName = new PointerByReference();
                        hr = item.GetDisplayName(SIGDN_FILESYSPATH, ppszName);
                        if (hr.intValue() == 0) {
                            Pointer p = ppszName.getValue();
                            String path = p.getWideString(0);
                            Ole32.INSTANCE.CoTaskMemFree(p);
                            return new File(path);
                        }
                    } finally {
                        item.Release();
                    }
                }
            } finally {
                dialog.Release();
            }
        } catch (Throwable t) {
            t.printStackTrace();
            return fallback(parent);
        } finally {
            Ole32.INSTANCE.CoUninitialize();
        }
        
        return null;
    }

    private static File fallback(Component parent) {
        javax.swing.JFileChooser fileChooser = new javax.swing.JFileChooser();
        fileChooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
        fileChooser.setDialogTitle("Select Folder to Protect");
        fileChooser.setApproveButtonText("Select");
        if (fileChooser.showDialog(parent, "Select") == javax.swing.JFileChooser.APPROVE_OPTION) {
            return fileChooser.getSelectedFile();
        }
        return null;
    }
}
