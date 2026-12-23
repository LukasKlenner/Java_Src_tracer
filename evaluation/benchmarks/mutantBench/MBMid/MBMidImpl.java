// MutantBench programs/Mid.java (method body verbatim, main renamed to mid; mutants are applied by import_mutantbench.py)

public class MBMidImpl
{

    /*@ normal_behavior
      @ requires -128 <= a && a <= 127 && -128 <= b && b <= 127 && -128 <= c && c <= 127;
      @ ensures (a <= b && b <= c) || (c <= b && b <= a) ==> \result == b;
      @ ensures (b <= a && a <= c) || (c <= a && a <= b) ==> \result == a;
      @ ensures (a <= c && c <= b) || (b <= c && c <= a) ==> \result == c;
      @*/
    public static int mid( int a, int b, int c )
    {
		int mid;
		if (a < b) {
			if (c < b) {
				if (a < c) {
					mid = c;
				} else {
					mid = a;
				}
			} else {
				mid = b;
			}
		} else {
			if (c > b) {
				if (a > c) {
					mid = c;
				} else {
					mid = a;
				}
			} else {
				mid = b;
			}
		}
		return mid;
	}

}
