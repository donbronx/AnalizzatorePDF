import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.multipdf.PDFMergerUtility;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class MyStart {

    private static final String DEFAULT_ROOT_PATH = "/Users/danilopanzarella/Downloads/Pegaso/DigitalMarketing";
    private static final String ERROR_DIRECTORY_NAME = "error";
    private static final Pattern LEADING_NUMBER_PATTERN = Pattern.compile("^(\\d+)");

    public static void main(String[] args) {
        Path rootPath;

        try {
            rootPath = resolveRootPath(args);
        } catch (InvalidPathException exception) {
            System.err.println("Il path fornito non e' valido: " + exception.getInput());
            return;
        }

        if (!Files.isDirectory(rootPath)) {
            System.err.println("Il path non esiste o non e' una cartella: " + rootPath);
            return;
        }

        System.out.println("Path radice: " + rootPath);

        List<Path> directories;
        try {
            directories = collectDirectories(rootPath);
        } catch (IOException exception) {
            System.err.println("Impossibile leggere la struttura delle cartelle: " + exception.getMessage());
            return;
        }

        for (Path directory : directories) {
            processDirectory(directory);
        }
    }

    private static Path resolveRootPath(String[] args) {
        if (args.length > 0 && !args[0].isBlank()) {
            return Path.of(args[0].trim()).toAbsolutePath().normalize();
        }

        return Path.of(DEFAULT_ROOT_PATH).toAbsolutePath().normalize();
    }

    private static List<Path> collectDirectories(Path rootPath) throws IOException {
        try (Stream<Path> stream = Files.walk(rootPath)) {
            return stream
                    .filter(Files::isDirectory)
                    .filter(path -> isProcessableDirectory(rootPath, path))
                    .sorted(Comparator.comparing(path -> path.toAbsolutePath().normalize().toString()))
                    .toList();
        }
    }

    private static boolean isProcessableDirectory(Path rootPath, Path candidate) {
        Path relativePath = rootPath.relativize(candidate);

        for (Path segment : relativePath) {
            if (ERROR_DIRECTORY_NAME.equalsIgnoreCase(segment.toString())) {
                return false;
            }
        }

        return true;
    }

    private static void processDirectory(Path directory) {
        String directoryName = resolveDirectoryName(directory);
        Path outputFile = directory.resolve(directoryName + ".pdf");

        List<Path> pdfFiles;
        try {
            pdfFiles = listDirectPdfFiles(directory);
        } catch (IOException exception) {
            System.err.println("Impossibile leggere la cartella " + directory + ": " + exception.getMessage());
            return;
        }

        if (pdfFiles.isEmpty()) {
            return;
        }

        System.out.println();
        System.out.println("Elaborazione cartella: " + directory);

        List<PdfCandidate> candidates = new ArrayList<>();

        for (Path pdfFile : pdfFiles) {
            if (shouldIgnoreExistingOutput(pdfFile, outputFile)) {
                System.out.println("Ignoro il file di output esistente: " + pdfFile.getFileName());
                continue;
            }

            String fileName = pdfFile.getFileName().toString();
            Long sortNumber = extractLeadingNumber(fileName);

            if (sortNumber == null) {
                moveToError(directory, pdfFile, "nome file non valido per l'ordinamento");
                continue;
            }

            if (pdfFile.equals(outputFile)) {
                moveToError(directory, pdfFile, "il nome del file coincide con il nome del PDF finale");
                continue;
            }

            candidates.add(new PdfCandidate(pdfFile, sortNumber, fileName));
        }

        candidates.sort(
                Comparator.comparingLong(PdfCandidate::sortNumber)
                        .thenComparing(PdfCandidate::fileName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PdfCandidate::fileName)
        );

        if (candidates.isEmpty()) {
            System.out.println("Nessun PDF valido da mergiare nella cartella.");
            return;
        }

        int mergedPages = 0;

        try (PDDocument mergedDocument = new PDDocument()) {
            PDFMergerUtility mergerUtility = new PDFMergerUtility();

            for (PdfCandidate candidate : candidates) {
                try (PDDocument sourceDocument = PDDocument.load(candidate.path().toFile())) {
                    int totalPages = sourceDocument.getNumberOfPages();

                    if (totalPages <= 3) {
                        moveToError(directory, candidate.path(), "numero di pagine insufficiente");
                        continue;
                    }

                    sourceDocument.removePage(totalPages - 1);
                    sourceDocument.removePage(1);
                    sourceDocument.removePage(0);

                    int importedPages = sourceDocument.getNumberOfPages();
                    mergerUtility.appendDocument(mergedDocument, sourceDocument);

                    mergedPages += importedPages;
                    System.out.println("Aggiunto " + candidate.fileName() + " con " + importedPages + " pagine utili.");
                } catch (Exception exception) {
                    moveToError(directory, candidate.path(), "errore durante la lettura o il merge: " + exception.getMessage());
                }
            }

            if (mergedPages == 0) {
                System.out.println("Nessuna pagina valida trovata. Nessun PDF finale creato.");
                return;
            }

            Files.deleteIfExists(outputFile);
            mergedDocument.save(outputFile.toFile());
            System.out.println("Creato PDF finale: " + outputFile.getFileName() + " (" + mergedPages + " pagine).");
        } catch (IOException exception) {
            System.err.println("Errore nel salvataggio del PDF finale per " + directory + ": " + exception.getMessage());
        }
    }

    private static List<Path> listDirectPdfFiles(Path directory) throws IOException {
        try (Stream<Path> stream = Files.list(directory)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString(), String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }
    }

    private static boolean shouldIgnoreExistingOutput(Path pdfFile, Path outputFile) {
        if (!pdfFile.equals(outputFile)) {
            return false;
        }

        return extractLeadingNumber(pdfFile.getFileName().toString()) == null;
    }

    private static Long extractLeadingNumber(String fileName) {
        Matcher matcher = LEADING_NUMBER_PATTERN.matcher(fileName);

        if (!matcher.find()) {
            return null;
        }

        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static void moveToError(Path directory, Path pdfFile, String reason) {
        Path errorDirectory = directory.resolve(ERROR_DIRECTORY_NAME);

        try {
            Files.createDirectories(errorDirectory);
            Path target = errorDirectory.resolve(pdfFile.getFileName());
            Files.move(pdfFile, target, StandardCopyOption.REPLACE_EXISTING);
            System.out.println("PDF da verificare spostato in error: " + pdfFile.getFileName() + " - Motivo: " + reason);
        } catch (IOException exception) {
            System.err.println("Impossibile spostare in error il file " + pdfFile + ": " + exception.getMessage());
        }
    }

    private static String resolveDirectoryName(Path directory) {
        Path fileName = directory.getFileName();
        if (fileName != null) {
            return fileName.toString();
        }

        return "merged";
    }

    private record PdfCandidate(Path path, long sortNumber, String fileName) {
    }
}
