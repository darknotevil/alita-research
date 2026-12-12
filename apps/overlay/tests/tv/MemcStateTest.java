package local.mitv.diagnostics;
public final class MemcStateTest {
    private static void expect(Long effect,String expected){
        if(!Reading.memcState(effect).equals(expected))throw new AssertionError("MEMC effect="+effect);
    }
    public static void main(String[] args){
        expect(null,"N/A");expect(-1L,"N/A");expect(0L,"OFF");
        expect(1L,"ON");expect(2L,"ON");expect(3L,"ON");
        expect(4L,"OFF");expect(5L,"N/A");
        System.out.println("8 MEMC effect-state checks passed (including low1 and bypass4)");
    }
}
