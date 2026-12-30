$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class TrackMasterForeground {
    [StructLayout(LayoutKind.Sequential)]
    public struct InputInfo { public uint Size; public uint Tick; }

    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("user32.dll")] public static extern bool GetLastInputInfo(ref InputInfo info);
    [DllImport("kernel32.dll")] private static extern uint GetTickCount();

    public static string Sample() {
        InputInfo info = new InputInfo { Size = (uint)Marshal.SizeOf(typeof(InputInfo)) };
        if (!GetLastInputInfo(ref info)) return "";
        if (unchecked(GetTickCount() - info.Tick) >= 120000) return ":idle";
        IntPtr window = GetForegroundWindow();
        uint process;
        if (window == IntPtr.Zero || GetWindowThreadProcessId(window, out process) == 0) return "";
        try { return System.Diagnostics.Process.GetProcessById((int)process).ProcessName; }
        catch (ArgumentException) { return ""; }
    }
}
'@
while ($true) {
    [Console]::WriteLine([TrackMasterForeground]::Sample())
    Start-Sleep -Seconds 5
}
