package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.Locale;

/**
 * Pre-flight hardware capability diagnostic checker for the rootless desktop terminal environment.
 * Evaluates device RAM and storage headroom before allocating multi-megabyte Linux userlands or runtimes.
 */
public final class HardwareCapabilityChecker {

    public static final long LOW_RAM_THRESHOLD_MB = 2048; // <= 2GB RAM
    public static final long LOW_STORAGE_THRESHOLD_MB = 300; // < 300MB available storage

    public static final class DeviceDiagnostic {
        public final boolean isLowRam;
        public final long totalRamMb;
        public final long availableStorageMb;

        public DeviceDiagnostic(boolean isLowRam, long totalRamMb, long availableStorageMb) {
            this.isLowRam = isLowRam;
            this.totalRamMb = totalRamMb;
            this.availableStorageMb = availableStorageMb;
        }

        public boolean isStorageLow() {
            return availableStorageMb < LOW_STORAGE_THRESHOLD_MB;
        }

        public boolean isStorageSufficient(long requiredMb) {
            return availableStorageMb >= requiredMb;
        }

        @NonNull
        public String getFormattedRam() {
            return String.format(Locale.US, "%.1f GB", totalRamMb / 1024.0);
        }

        @NonNull
        public String getFormattedStorage() {
            if (availableStorageMb >= 1024) {
                return String.format(Locale.US, "%.1f GB", availableStorageMb / 1024.0);
            }
            return availableStorageMb + " MB";
        }
    }

    private HardwareCapabilityChecker() {
    }

    /**
     * Checks device RAM and available private storage via {@link DeviceEnvironmentPort}.
     *
     * @return the diagnostic assessment of device resources
     */
    @NonNull
    public static DeviceDiagnostic checkDevice() {
        DeviceEnvironmentPort env = DeviceEnvironmentPort.Global.get();
        long totalRamMb = env.getTotalRamMb();
        if (totalRamMb <= 0L) {
            totalRamMb = LOW_RAM_THRESHOLD_MB;
        }
        boolean isLowRam = totalRamMb <= LOW_RAM_THRESHOLD_MB;
        long availableStorageMb = env.getAvailableStorageMb(StoragePaths.Global.get().filesDir());
        return new DeviceDiagnostic(isLowRam, totalRamMb, availableStorageMb);
    }

    /**
     * Compatibility overload; ignores {@code context} and delegates to {@link #checkDevice()}.
     */
    @NonNull
    public static DeviceDiagnostic checkDevice(@Nullable Object context) {
        return checkDevice();
    }

    /**
     * Evaluates diagnostic status from raw values (useful for testing and simulated environments).
     *
     * @param totalRamMb         total RAM in megabytes
     * @param availableStorageMb available storage in megabytes
     * @return device diagnostic assessment
     */
    @NonNull
    public static DeviceDiagnostic evaluate(long totalRamMb, long availableStorageMb) {
        boolean isLowRam = totalRamMb <= LOW_RAM_THRESHOLD_MB;
        return new DeviceDiagnostic(isLowRam, totalRamMb, availableStorageMb);
    }
}
