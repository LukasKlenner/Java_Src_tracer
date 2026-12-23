// MutantBench programs/Triangle.java (method bodies verbatim; mutants are applied by import_mutantbench.py)

public class MBTriangleImpl
{

    private static final int INVALID = 4;

    private static final int SCALENE = 1;

    private static final int ISOSCELES = 2;

    private static final int EQUILATERAL = 3;

    /*@ normal_behavior
      @ requires -128 <= a && a <= 127 && -128 <= b && b <= 127 && -128 <= c && c <= 127;
      @ ensures (a <= 0 || b <= 0 || c <= 0) ==> \result == 4;
      @ ensures a > 0 && b > 0 && c > 0 && a != b && a != c && b != c
      @         ==> \result == ((a + b < c || a + c < b || b + c < a) ? 4 : 1);
      @ ensures a > 0 && b > 0 && c > 0 && a == b && b == c ==> \result == 3;
      @ ensures a > 0 && b > 0 && c > 0 && a == b && a != c ==> \result == (a + b > c ? 2 : 4);
      @ ensures a > 0 && b > 0 && c > 0 && a == c && a != b ==> \result == (a + c > b ? 2 : 4);
      @ ensures a > 0 && b > 0 && c > 0 && b == c && a != b ==> \result == (b + c > a ? 2 : 4);
      @*/
    public static  int classify( int a, int b, int c )
    {
        int trian;
        if (a <= 0 || b <= 0 || c <= 0) {
            return INVALID;
        }
        trian = 0;
        if (a == b) {
            trian = trian + 1;
        }
        if (a == c) {
            trian = trian + 2;
        }
        if (b == c) {
            trian = trian + 3;
        }
        if (trian == 0) {
            if (a + b < c || a + c < b || b + c < a) {
                return INVALID;
            } else {
                return SCALENE;
            }
        }
        if (trian > 3) {
            return EQUILATERAL;
        }
        if (trian == 1 && a + b > c) {
            return ISOSCELES;
        } else {
            if (trian == 2 && a + c > b) {
                return ISOSCELES;
            } else {
                if (trian == 3 && b + c > a) {
                    return ISOSCELES;
                }
            }
        }
        return INVALID;
    }

}
