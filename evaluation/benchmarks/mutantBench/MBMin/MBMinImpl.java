// MutantBench programs/Min.java (method body verbatim; mutants are applied by import_mutantbench.py)

public class MBMinImpl
{

    /*@ normal_behavior
      @ requires -128 <= I && I <= 127 && -128 <= J && J <= 127;
      @ ensures \result == (J < I ? J : I);
      @*/
    public static int min(int I, int J)
{
	int Min;
    Min = I;
    if(J<I) {
 	   Min=J;}
    return Min;
}

}
