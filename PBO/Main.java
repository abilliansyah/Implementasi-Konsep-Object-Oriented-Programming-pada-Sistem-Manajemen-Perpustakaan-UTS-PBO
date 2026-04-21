import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

class DomainRuleViolation extends RuntimeException {
    public DomainRuleViolation(String message) { super(message); }
}

final class PatronId {
    private final String value;
    public PatronId(String value) {
        if (value == null || !value.matches("\\d{10}")) throw new DomainRuleViolation("Format NIM tidak valid (harus 10 digit angka).");
        this.value = value;
    }
    public String getValue() { return value; }
    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        return value.equals(((PatronId) o).value);
    }
    @Override public int hashCode() { return Objects.hash(value); }
}

final class AssetId {
    private final String value;
    public AssetId(String value) { this.value = Objects.requireNonNull(value); }
    public String getValue() { return value; }
    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        return value.equals(((AssetId) o).value);
    }
    @Override public int hashCode() { return Objects.hash(value); }
}

interface BorrowingPolicy {
    int evaluateCapacity(PatronId patronId);
}

final class InstitutionalNimPolicy implements BorrowingPolicy {
    @Override
    public int evaluateCapacity(PatronId patronId) {
        String nim = patronId.getValue();
        int terminalDigit = nim.charAt(nim.length() - 1) - '0';
        if (terminalDigit <= 3) return 2;
        if (terminalDigit <= 6) return 3;
        return 5;
    }
}

abstract class LibraryAsset {
    private final AssetId id;
    private final String title;
    private boolean circulating;

    protected LibraryAsset(AssetId id, String title) {
        this.id = id;
        this.title = title;
        this.circulating = false;
    }

    public void dispatch() {
        if (circulating) throw new DomainRuleViolation("Buku ini sedang tidak tersedia di rak.");
        circulating = true;
    }

    public void retrieve() { circulating = false; }
    public AssetId getId() { return id; }
    public String getTitle() { return title; }
    public boolean isCirculating() { return circulating; }
}

final class Book extends LibraryAsset {
    private final String author;
    public Book(AssetId id, String title, String author) {
        super(id, title);
        this.author = author;
    }
    public String getAuthor() { return author; }
}

final class ActiveLoan {
    private final AssetId assetId;
    private final LocalDateTime issueDate;
    private final LocalDateTime maturityDate;

    public ActiveLoan(AssetId assetId, LocalDateTime issueDate, LocalDateTime maturityDate) {
        this.assetId = assetId;
        this.issueDate = issueDate;
        this.maturityDate = maturityDate;
    }

    public AssetId getAssetId() { return assetId; }
    public LocalDateTime getIssueDate() { return issueDate; }
    public LocalDateTime getMaturityDate() { return maturityDate; }
}

final class Patron {
    private final PatronId id;
    private final String fullName;
    private final int capacityLimit;
    private final Map<AssetId, ActiveLoan> holdings;

    public Patron(PatronId id, String fullName, BorrowingPolicy policy) {
        this.id = id;
        this.fullName = fullName;
        this.capacityLimit = policy.evaluateCapacity(id);
        this.holdings = new HashMap<>();
    }

    public void acquire(AssetId assetId, LocalDateTime issueDate, LocalDateTime maturityDate) {
        if (holdings.size() >= capacityLimit) throw new DomainRuleViolation("Batas maksimal peminjaman tercapai.");
        holdings.put(assetId, new ActiveLoan(assetId, issueDate, maturityDate));
    }

    public ActiveLoan surrender(AssetId assetId) {
        return Optional.ofNullable(holdings.remove(assetId))
            .orElseThrow(() -> new DomainRuleViolation("Data peminjaman tidak ditemukan pada anggota ini."));
    }

    public PatronId getId() { return id; }
    public String getFullName() { return fullName; }
    public int getCapacityLimit() { return capacityLimit; }
    public Collection<ActiveLoan> getHoldings() { return Collections.unmodifiableCollection(holdings.values()); }
}

interface AssetRepository {
    void persist(LibraryAsset asset);
    Optional<LibraryAsset> fetch(AssetId id);
    Collection<LibraryAsset> fetchAll();
}

interface PatronRepository {
    void persist(Patron patron);
    Optional<Patron> fetch(PatronId id);
    Collection<Patron> fetchAll();
}

final class InMemoryAssetAdapter implements AssetRepository {
    private final Map<AssetId, LibraryAsset> store = new ConcurrentHashMap<>();
    @Override public void persist(LibraryAsset asset) { store.put(asset.getId(), asset); }
    @Override public Optional<LibraryAsset> fetch(AssetId id) { return Optional.ofNullable(store.get(id)); }
    @Override public Collection<LibraryAsset> fetchAll() { return store.values(); }
}

final class InMemoryPatronAdapter implements PatronRepository {
    private final Map<PatronId, Patron> store = new ConcurrentHashMap<>();
    @Override public void persist(Patron patron) { store.put(patron.getId(), patron); }
    @Override public Optional<Patron> fetch(PatronId id) { return Optional.ofNullable(store.get(id)); }
    @Override public Collection<Patron> fetchAll() { return store.values(); }
}

final class CirculationUseCase {
    private final AssetRepository assets;
    private final PatronRepository patrons;
    private static final int STANDARD_TERM = 14;

    public CirculationUseCase(AssetRepository assets, PatronRepository patrons) {
        this.assets = assets;
        this.patrons = patrons;
    }

    public void executeCheckout(PatronId patronId, AssetId assetId) {
        processCheckout(patronId, assetId, STANDARD_TERM);
    }

    public void executeCheckout(PatronId patronId, AssetId assetId, int durationDays) {
        processCheckout(patronId, assetId, durationDays);
    }

    private void processCheckout(PatronId patronId, AssetId assetId, int durationDays) {
    // 1. Validasi Batas Maksimal (Input Guard)
    if (durationDays > 14) {
        throw new DomainRuleViolation("Durasi peminjaman melampaui batas maksimal (14 Hari).");
    }

    Patron patron = patrons.fetch(patronId).orElseThrow(() -> new DomainRuleViolation("Anggota tidak ditemukan."));
    LibraryAsset asset = assets.fetch(assetId).orElseThrow(() -> new DomainRuleViolation("Buku tidak ditemukan."));

    synchronized (asset) {
        asset.dispatch();
        LocalDateTime now = LocalDateTime.now();
        // 2. Kalkulasi waktu berdasarkan durasi yang sudah tervalidasi
        LocalDateTime maturity = now.plusDays(durationDays);
        patron.acquire(assetId, now, maturity);
        }
    }

    public void executeCheckin(PatronId patronId, AssetId assetId) {
        Patron patron = patrons.fetch(patronId).orElseThrow(() -> new DomainRuleViolation("Anggota tidak ditemukan."));
        LibraryAsset asset = assets.fetch(assetId).orElseThrow(() -> new DomainRuleViolation("Buku tidak ditemukan."));

        synchronized (asset) {
            ActiveLoan loan = patron.surrender(assetId);
            asset.retrieve();
            evaluatePenalty(loan.getMaturityDate());
        }
    }

    private void evaluatePenalty(LocalDateTime maturityDate) {
        Duration duration = Duration.between(maturityDate, LocalDateTime.now());
        if (!duration.isNegative()) {
            long daysLate = duration.toDays();
            long fine = (daysLate + 1) * 5000;
            System.out.printf("[DENDA TERDETEKSI] Terlambat %d hari. Total: Rp %,d%n", daysLate, fine);
        }
    }
}

final class ConsoleInterface {
    private final CirculationUseCase circulation;
    private final AssetRepository assets;
    private final PatronRepository patrons;
    private final BorrowingPolicy policy;
    private final Scanner scanner = new Scanner(System.in);
    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss");

    public ConsoleInterface(CirculationUseCase circulation, AssetRepository assets, PatronRepository patrons, BorrowingPolicy policy) {
        this.circulation = circulation;
        this.assets = assets;
        this.patrons = patrons;
        this.policy = policy;
    }

    private void clearBuffer() {
        try {
            if (System.getProperty("os.name").contains("Windows")) {
                new ProcessBuilder("cmd", "/c", "cls").inheritIO().start().waitFor();
            } else {
                System.out.print("\033[H\033[2J"); System.out.flush();
            }
        } catch (Exception ignored) {}
    }

    public void boot() {
        while (true) {
            clearBuffer();
            System.out.println("=================================================");
            System.out.println("     SISTEM INFORMASI PERPUSTAKAAN MODERN        ");
            System.out.println("     Arsitek: Muhammad Fahriz Abiliansyah        ");
            System.out.println("=================================================");
            System.out.println("[1] Katalog Buku Tersedia");
            System.out.println("[2] Daftar Anggota Terdaftar");
            System.out.println("[3] Registrasi Anggota Baru");
            System.out.println("[4] Proses Peminjaman Buku");
            System.out.println("[5] Proses Pengembalian Buku");
            System.out.println("[6] Monitoring Pinjaman Aktif");
            System.out.println("[0] Keluar Aplikasi");
            System.out.println("=================================================");
            System.out.print("Pilih Menu: ");
            
            String cmd = scanner.nextLine();
            if (cmd.equals("0")) break;
            
            try {
                System.out.println("-------------------------------------------------");
                dispatchCommand(cmd);
            } catch (Exception e) {
                System.err.println("\n[SISTEM MENOLAK] " + e.getMessage());
            }
            System.out.println("\nTekan ENTER untuk melanjutkan...");
            scanner.nextLine();
        }
    }

    private void dispatchCommand(String cmd) {
        switch (cmd) {
            case "1": showInventory(); break;
            case "2": showPatrons(); break;
            case "3": registerPatron(); break;
            case "4": checkoutAsset(); break;
            case "5": checkinAsset(); break;
            case "6": monitorActiveLoans(); break;
            default: throw new IllegalArgumentException("Menu tidak tersedia.");
        }
    }

    private void showInventory() {
        System.out.println("DAFTAR INVENTARIS BUKU:");
        assets.fetchAll().forEach(a -> {
            String status = a.isCirculating() ? "DIPINJAM" : "TERSEDIA";
            String author = a instanceof Book ? ((Book) a).getAuthor() : "N/A";
            System.out.printf("[%s] %s | Penulis: %s | Status: %s%n", a.getId().getValue(), a.getTitle(), author, status);
        });
    }

    private void showPatrons() {
        System.out.println("DAFTAR ANGGOTA:");
        patrons.fetchAll().forEach(p -> System.out.printf("NIM: %s | Nama: %-20s | Kapasitas: %d | Aktif: %d%n", 
            p.getId().getValue(), p.getFullName(), p.getCapacityLimit(), p.getHoldings().size()));
    }

    private void registerPatron() {
        System.out.print("Masukkan NIM: "); String nim = scanner.nextLine();
        System.out.print("Masukkan Nama Lengkap: "); String name = scanner.nextLine();
        patrons.persist(new Patron(new PatronId(nim), name, policy));
        System.out.println("[SUKSES] Anggota berhasil didaftarkan ke sistem.");
    }

    private void checkoutAsset() {
        System.out.print("NIM Peminjam: "); PatronId pId = new PatronId(scanner.nextLine());
        System.out.print("ID Buku: "); AssetId aId = new AssetId(scanner.nextLine());
        System.out.print("Durasi Pinjam (Hari): "); int days = Integer.parseInt(scanner.nextLine());
        circulation.executeCheckout(pId, aId, days);
        System.out.println("[SUKSES] Transaksi peminjaman telah divalidasi.");
    }

    private void checkinAsset() {
        System.out.print("NIM Peminjam: "); PatronId pId = new PatronId(scanner.nextLine());
        System.out.print("ID Buku: "); AssetId aId = new AssetId(scanner.nextLine());
        circulation.executeCheckin(pId, aId);
        System.out.println("[SUKSES] Buku telah diterima kembali oleh sistem.");
    }

    private void monitorActiveLoans() {
        System.out.println("MONITORING REAL-TIME PINJAMAN AKTIF:");
        LocalDateTime now = LocalDateTime.now();
        boolean found = false;

        for (Patron p : patrons.fetchAll()) {
            for (ActiveLoan l : p.getHoldings()) {
                found = true;
                LibraryAsset a = assets.fetch(l.getAssetId()).orElseThrow();
                Duration d = Duration.between(now, l.getMaturityDate());
                
                System.out.printf("Anggota : %s (%s)%n", p.getFullName(), p.getId().getValue());
                System.out.printf("Buku    : %s%n", a.getTitle());
                System.out.printf("Pinjam  : %s%n", l.getIssueDate().format(formatter));
                System.out.printf("Tenggat : %s%n", l.getMaturityDate().format(formatter));
                
                if (d.isNegative()) {
                    System.out.println("Status  : [KETERLAMBATAN KRITIS]");
                } else {
                    System.out.printf("Sisa    : %d Hari, %d Jam, %d Menit, %d Detik%n", 
                        d.toDaysPart(), d.toHoursPart(), d.toMinutesPart(), d.toSecondsPart());
                }
                System.out.println("-------------------------------------------------");
            }
        }
        if (!found) System.out.println("Tidak ada transaksi peminjaman aktif saat ini.");
    }
}

public class Main {
    public static void main(String[] args) {
        AssetRepository assetRepo = new InMemoryAssetAdapter();
        PatronRepository patronRepo = new InMemoryPatronAdapter();
        BorrowingPolicy policy = new InstitutionalNimPolicy();
        
        CirculationUseCase circulation = new CirculationUseCase(assetRepo, patronRepo);
        
        assetRepo.persist(new Book(new AssetId("B01"), "Clean Architecture", "Robert C. Martin"));
        assetRepo.persist(new Book(new AssetId("B02"), "Domain-Driven Design", "Eric Evans"));
        assetRepo.persist(new Book(new AssetId("B03"), "Test Driven Development", "Kent Beck"));
        
        patronRepo.persist(new Patron(new PatronId("3337240087"), "Muhammad Fahriz Abiliansyah", policy));

        new ConsoleInterface(circulation, assetRepo, patronRepo, policy).boot();
    }
}