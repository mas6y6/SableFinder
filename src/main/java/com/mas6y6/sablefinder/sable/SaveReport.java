package com.mas6y6.sablefinder.sable;

import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class SaveReport {
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    public static Path save(MinecraftServer server, SableStorageRepair.RepairReport report) throws IOException {
        Files.createDirectories(server.getServerDirectory().resolve("logs").resolve("sablefinder"));
        String timestamp = LocalDateTime.now().format(FORMAT);

        Path path;

        if (report.apply()) {
            path = server.getServerDirectory().resolve("logs").resolve("sablefinder").resolve(timestamp+"-repair.log");
        } else {
            path = server.getServerDirectory().resolve("logs").resolve("sablefinder").resolve(timestamp+"-scan.log");
        }

        PrintWriter writer = new PrintWriter(Files.newBufferedWriter(path));
        writer.write("-- SableFinder --\n");
        writer.write("Mode: " + (report.apply() ? "apply" : "scan") + "\n");
        writer.write("Summary: " + report.summary() + "\n");
        writer.write("Scanned Pointers: "+report.scannedPointers()+"\n");
        writer.write("Scanned Records: "+report.scannedRecords()+"\n");
        writer.write("Loaded/Skipped: "+report.loadedSkipped()+"\n");
        writer.write("Dangling Pointers: "+report.danglingPointers()+"\n");
        writer.write("Duplicate Pointers: "+report.duplicatePointers()+"\n");
        writer.write("Misplaced Pointers: "+report.misplacedPointers()+"\n");
        writer.write("Unreadable Records: "+report.unreadableRecords()+"\n");
        writer.write("Fixed: "+report.fixed()+"\n\n");

        if (report.details().isEmpty()) {
            writer.write("No broken/stale pointers found.\n");
        } else {
            report.details().forEach((detail) -> writer.write(detail + "\n"));
        }

        writer.close();
        return path;
    }

    public static Path save(MinecraftServer server, SableStorageRepair.InspectionReport report) throws IOException {
        Files.createDirectories(server.getServerDirectory().resolve("logs").resolve("sablefinder"));
        String timestamp = LocalDateTime.now().format(FORMAT);

        Path path = server.getServerDirectory().resolve("logs").resolve("sablefinder").resolve(timestamp + "-inspect.log");

        PrintWriter writer = new PrintWriter(Files.newBufferedWriter(path));
        writer.write("-- SableFinder --\n");
        writer.write("Mode: inspect\n");
        writer.write("Summary: " + report.summary() + "\n\n");

        if (report.details().isEmpty()) {
            writer.write("No state found for this contraption.\n");
        } else {
            report.details().forEach(detail -> writer.write(detail + "\n"));
        }

        writer.close();
        return path;
    }
}
