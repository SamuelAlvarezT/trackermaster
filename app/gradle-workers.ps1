param(
    [long]$AvailableMemoryKiB = -1,
    [int]$LogicalProcessors = [Environment]::ProcessorCount
)

# Conservative fallback when Windows cannot report available memory.
if ($AvailableMemoryKiB -lt 0) {
    try {
        $AvailableMemoryKiB = [long](Get-CimInstance -ClassName Win32_OperatingSystem -ErrorAction Stop).FreePhysicalMemory
    } catch {
        $AvailableMemoryKiB = 0
    }
}

# 4 GiB free leaves room for the daemon, Android build tools and Windows.
if ($LogicalProcessors -ge 4 -and $AvailableMemoryKiB -ge (4 * 1MB)) {
    2
} else {
    1
}
